package com.tomato.dispatch.ops;

import com.tomato.dispatch.actor.RiderEntity;
import com.tomato.dispatch.actor.RiderRepository;
import com.tomato.dispatch.config.TomatoProperties;
import com.tomato.dispatch.dispatch.DispatchOfferRepository;
import com.tomato.dispatch.dispatch.DispatchQueue;
import com.tomato.dispatch.dispatch.DispatchService;
import com.tomato.dispatch.dispatch.OfferStatus;
import com.tomato.dispatch.location.RiderLocationService;
import com.tomato.dispatch.order.OrderDtos;
import com.tomato.dispatch.order.OrderEntity;
import com.tomato.dispatch.order.OrderRepository;
import com.tomato.dispatch.order.OrderService;
import com.tomato.dispatch.order.OrderStatus;
import com.tomato.dispatch.support.SupportTools;
import com.tomato.dispatch.tracking.RealtimeBroker;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RestController
@RequestMapping("/api/ops")
@Tag(name = "Ops", description = "Admin dispatch console metrics, delay classification, and live fleet view")
public class OpsController {

    private static final Set<OrderStatus> ACTIVE_STATUSES =
            EnumSet.of(OrderStatus.PLACED, OrderStatus.ACCEPTED, OrderStatus.READY, OrderStatus.PICKED_UP);

    private final OrderRepository orderRepository;
    private final OrderService orderService;
    private final RiderRepository riderRepository;
    private final RiderLocationService locationService;
    private final DispatchOfferRepository offerRepository;
    private final DispatchQueue dispatchQueue;
    private final DispatchService dispatchService;
    private final RealtimeBroker realtimeBroker;
    private final SupportTools supportTools;
    private final TomatoProperties properties;
    private final Clock clock;

    public OpsController(OrderRepository orderRepository,
                         OrderService orderService,
                         RiderRepository riderRepository,
                         RiderLocationService locationService,
                         DispatchOfferRepository offerRepository,
                         DispatchQueue dispatchQueue,
                         DispatchService dispatchService,
                         RealtimeBroker realtimeBroker,
                         SupportTools supportTools,
                         TomatoProperties properties,
                         Clock clock) {
        this.orderRepository = orderRepository;
        this.orderService = orderService;
        this.riderRepository = riderRepository;
        this.locationService = locationService;
        this.offerRepository = offerRepository;
        this.dispatchQueue = dispatchQueue;
        this.dispatchService = dispatchService;
        this.realtimeBroker = realtimeBroker;
        this.supportTools = supportTools;
        this.properties = properties;
        this.clock = clock;
    }

    @GetMapping("/overview")
    @Operation(summary = "High-level ops KPIs including surge multiplier, queue depth, and order counts")
    public Map<String, Object> overview() {
        Instant cutoff = clock.instant().minusSeconds(properties.getRider().getOfflineAfterSeconds());
        Map<String, Object> statusCounts = new LinkedHashMap<>();
        for (OrderStatus s : OrderStatus.values()) {
            statusCounts.put(s.name(), orderRepository.countByStatus(s));
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("orders_by_status", statusCounts);
        res.put("unassigned_ready_orders", orderRepository.countByStatusAndAssignedRiderIdIsNull(OrderStatus.READY));
        res.put("total_riders", riderRepository.count());
        res.put("online_riders", riderRepository.countByOnlineTrueAndLastSeenAtGreaterThanEqual(cutoff));
        res.put("pending_offers", offerRepository.countByStatus(OfferStatus.PENDING));
        res.put("dispatch_queue_depth", dispatchQueue.size());
        res.put("surge_multiplier", dispatchService.computeSurgeMultiplier());
        res.put("active_sse_connections", realtimeBroker.activeSubscriptions());
        res.put("timestamp", clock.instant());
        return res;
    }

    @GetMapping("/orders")
    @Operation(summary = "Recent orders for ops dashboard")
    public List<OrderDtos.OrderResponse> recentOrders() {
        return orderRepository.findTop100ByOrderByPlacedAtDesc().stream()
                .map(orderService::toResponse)
                .toList();
    }

    @GetMapping("/riders")
    @Operation(summary = "Fleet status with online state, location, and active load vs capacity")
    public List<Map<String, Object>> riders() {
        List<RiderEntity> all = riderRepository.findAll();
        return all.stream().map(r -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", r.getId());
            m.put("name", r.getName());
            m.put("online", locationService.isOnline(r));
            m.put("active_load", r.getActiveLoad());
            m.put("capacity", r.getCapacity());
            m.put("lat", r.getLastLat());
            m.put("lng", r.getLastLng());
            m.put("last_seen_at", r.getLastSeenAt());
            return m;
        }).toList();
    }

    @GetMapping("/offers")
    @Operation(summary = "Currently pending dispatch offers")
    public List<Map<String, Object>> pendingOffers() {
        return offerRepository.findByStatusOrderByOfferedAtDesc(OfferStatus.PENDING).stream()
                .map(o -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("offer_id", o.getId());
                    m.put("order_id", o.getOrderId());
                    m.put("rider_id", o.getRiderId());
                    m.put("status", o.getStatus().name());
                    m.put("distance_km", o.getDistanceKm());
                    m.put("score", o.getScore());
                    m.put("batch_order", o.isBatchOrder());
                    m.put("expires_at", o.getExpiresAt());
                    return m;
                }).toList();
    }

    @GetMapping("/delays")
    @Operation(summary = "Classify delay reasons across all active orders")
    public Map<String, Object> delays() {
        List<OrderEntity> active = orderRepository.findByStatusIn(ACTIVE_STATUSES);
        List<Map<String, Object>> classified = active.stream()
                .map(o -> supportTools.classifyDelayReason(o.getId()).result())
                .toList();

        Map<String, Long> byReason = new LinkedHashMap<>();
        for (Map<String, Object> c : classified) {
            String reason = String.valueOf(c.get("reason_code"));
            byReason.merge(reason, 1L, Long::sum);
        }

        return Map.of(
                "summary", byReason,
                "orders", classified,
                "generated_at", clock.instant()
        );
    }
}

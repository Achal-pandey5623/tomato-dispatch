package com.tomato.dispatch.support;

import com.tomato.dispatch.actor.RiderEntity;
import com.tomato.dispatch.actor.RiderRepository;
import com.tomato.dispatch.common.GeoUtils;
import com.tomato.dispatch.config.TomatoProperties;
import com.tomato.dispatch.dispatch.DispatchOfferEntity;
import com.tomato.dispatch.dispatch.DispatchOfferRepository;
import com.tomato.dispatch.dispatch.OfferStatus;
import com.tomato.dispatch.location.RiderLocationService;
import com.tomato.dispatch.location.RiderLocationStore;
import com.tomato.dispatch.order.OrderEntity;
import com.tomato.dispatch.order.OrderEventEntity;
import com.tomato.dispatch.order.OrderEventRepository;
import com.tomato.dispatch.order.OrderRepository;
import com.tomato.dispatch.order.OrderStatus;
import com.tomato.dispatch.order.PaymentStatus;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
public class SupportTools {

    private final OrderRepository orderRepository;
    private final OrderEventRepository orderEventRepository;
    private final RiderRepository riderRepository;
    private final RiderLocationService locationService;
    private final DispatchOfferRepository offerRepository;
    private final TomatoProperties properties;
    private final Clock clock;

    public SupportTools(OrderRepository orderRepository,
                        OrderEventRepository orderEventRepository,
                        RiderRepository riderRepository,
                        RiderLocationService locationService,
                        DispatchOfferRepository offerRepository,
                        TomatoProperties properties,
                        Clock clock) {
        this.orderRepository = orderRepository;
        this.orderEventRepository = orderEventRepository;
        this.riderRepository = riderRepository;
        this.locationService = locationService;
        this.offerRepository = offerRepository;
        this.properties = properties;
        this.clock = clock;
    }

    public record ToolCallResult(String tool, Map<String, Object> arguments, Map<String, Object> result) {}

    public ToolCallResult getOrderStatus(String orderId) {
        Map<String, Object> args = Map.of("order_id", orderId);
        Optional<OrderEntity> opt = orderRepository.findById(orderId);
        if (opt.isEmpty()) {
            return new ToolCallResult("get_order_status", args, Map.of("found", false, "order_id", orderId));
        }
        OrderEntity o = opt.get();
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("found", true);
        res.put("order_id", o.getId());
        res.put("status", o.getStatus().name());
        res.put("payment_status", o.getPaymentStatus().name());
        res.put("total", o.getTotal());
        res.put("currency", o.getCurrency());
        res.put("restaurant_id", o.getRestaurantId());
        res.put("assigned_rider_id", o.getAssignedRiderId());
        res.put("placed_at", o.getPlacedAt().toString());
        if (o.getAcceptedAt() != null) res.put("accepted_at", o.getAcceptedAt().toString());
        if (o.getReadyAt() != null) res.put("ready_at", o.getReadyAt().toString());
        if (o.getPickedUpAt() != null) res.put("picked_up_at", o.getPickedUpAt().toString());
        if (o.getDeliveredAt() != null) res.put("delivered_at", o.getDeliveredAt().toString());
        if (o.getCancelledAt() != null) res.put("cancelled_at", o.getCancelledAt().toString());
        return new ToolCallResult("get_order_status", args, res);
    }

    public ToolCallResult getOrderTimeline(String orderId) {
        Map<String, Object> args = Map.of("order_id", orderId);
        List<OrderEventEntity> events = orderEventRepository.findByOrderIdOrderByCreatedAtAsc(orderId);
        List<Map<String, Object>> timeline = events.stream().map(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("event_type", e.getEventType());
            m.put("from_status", e.getFromStatus());
            m.put("to_status", e.getToStatus());
            m.put("created_at", e.getCreatedAt().toString());
            return m;
        }).toList();
        return new ToolCallResult("get_order_timeline", args, Map.of("order_id", orderId, "events", timeline));
    }

    public ToolCallResult getRiderAndEta(String orderId) {
        Map<String, Object> args = Map.of("order_id", orderId);
        Optional<OrderEntity> opt = orderRepository.findById(orderId);
        if (opt.isEmpty()) {
            return new ToolCallResult("get_rider_and_eta", args, Map.of("found", false));
        }
        OrderEntity o = opt.get();
        if (o.getAssignedRiderId() == null) {
            return new ToolCallResult("get_rider_and_eta", args, Map.of(
                    "order_id", orderId,
                    "rider_assigned", false
            ));
        }
        RiderEntity rider = riderRepository.findById(o.getAssignedRiderId()).orElse(null);
        Optional<RiderLocationStore.RiderLocation> locOpt = locationService.getCurrentLocation(o.getAssignedRiderId());
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("order_id", orderId);
        res.put("rider_assigned", true);
        res.put("rider_id", o.getAssignedRiderId());
        if (rider != null) {
            res.put("rider_name", rider.getName());
            res.put("rider_online", locationService.isOnline(rider));
            if (rider.getLastSeenAt() != null) {
                res.put("rider_last_seen_seconds_ago", Duration.between(rider.getLastSeenAt(), clock.instant()).getSeconds());
            }
        }
        if (locOpt.isPresent()) {
            RiderLocationStore.RiderLocation loc = locOpt.get();
            res.put("lat", loc.lat());
            res.put("lng", loc.lng());
            double speed = properties.getRider().getAvgSpeedKmh();
            int etaSec = o.getStatus() == OrderStatus.PICKED_UP
                    ? GeoUtils.estimateEtaSeconds(GeoUtils.haversineKm(loc.lat(), loc.lng(), o.getDropoffLat(), o.getDropoffLng()), speed)
                    : GeoUtils.estimateEtaSeconds(
                            GeoUtils.haversineKm(loc.lat(), loc.lng(), o.getPickupLat(), o.getPickupLng())
                                    + GeoUtils.haversineKm(o.getPickupLat(), o.getPickupLng(), o.getDropoffLat(), o.getDropoffLng()),
                            speed);
            if (o.getStatus().isTerminal()) etaSec = 0;
            res.put("eta_seconds", etaSec);
            res.put("eta_minutes", Math.max(0, Math.round(etaSec / 60.0)));
        }
        return new ToolCallResult("get_rider_and_eta", args, res);
    }

    public ToolCallResult getDispatchState(String orderId) {
        Map<String, Object> args = Map.of("order_id", orderId);
        List<DispatchOfferEntity> offers = offerRepository.findByOrderIdOrderByOfferedAtAsc(orderId);
        long pending = offers.stream().filter(o -> o.getStatus() == OfferStatus.PENDING).count();
        long expired = offers.stream().filter(o -> o.getStatus() == OfferStatus.EXPIRED).count();
        long declined = offers.stream().filter(o -> o.getStatus() == OfferStatus.DECLINED).count();
        long accepted = offers.stream().filter(o -> o.getStatus() == OfferStatus.ACCEPTED).count();

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("order_id", orderId);
        res.put("total_offers", offers.size());
        res.put("pending_offers", pending);
        res.put("expired_offers", expired);
        res.put("declined_offers", declined);
        res.put("accepted_offers", accepted);
        return new ToolCallResult("get_dispatch_state", args, res);
    }

    public ToolCallResult classifyDelayReason(String orderId) {
        Map<String, Object> args = Map.of("order_id", orderId);
        Optional<OrderEntity> opt = orderRepository.findById(orderId);
        if (opt.isEmpty()) {
            return new ToolCallResult("classify_delay_reason", args, Map.of("reason_code", "ORDER_NOT_FOUND"));
        }
        OrderEntity o = opt.get();
        Instant now = clock.instant();
        String reasonCode;
        String summary;

        if (o.getStatus() == OrderStatus.CANCELLED) {
            reasonCode = "ORDER_CANCELLED";
            summary = "Order was cancelled.";
        } else if (o.getStatus() == OrderStatus.DELIVERED) {
            reasonCode = "ON_TIME";
            summary = "Order has been delivered.";
        } else if (o.getStatus() == OrderStatus.PLACED && o.getPaymentStatus() != PaymentStatus.SUCCEEDED) {
            reasonCode = "PAYMENT_PENDING";
            summary = "Order is still awaiting payment confirmation before the restaurant can accept it.";
        } else if (o.getStatus() == OrderStatus.ACCEPTED && o.getAcceptedAt() != null
                && Duration.between(o.getAcceptedAt(), now).toMinutes() >= 15) {
            reasonCode = "RESTAURANT_PREP_DELAY";
            long mins = Duration.between(o.getAcceptedAt(), now).toMinutes();
            summary = "Restaurant accepted the order " + mins + " minute(s) ago and has not marked it READY yet.";
        } else if (o.getStatus() == OrderStatus.READY && o.getAssignedRiderId() == null) {
            long expiredCount = offerRepository.countByOrderIdAndStatus(orderId, OfferStatus.EXPIRED);
            long declinedCount = offerRepository.countByOrderIdAndStatus(orderId, OfferStatus.DECLINED);
            long pendingCount = offerRepository.countByOrderIdAndStatus(orderId, OfferStatus.PENDING);
            if (expiredCount + declinedCount >= 2) {
                reasonCode = "OFFER_TIMEOUT_CHURN";
                summary = "Order is READY, but " + expiredCount + " rider offer(s) timed out and " + declinedCount + " were declined; dispatch is retrying nearby riders.";
            } else if (pendingCount == 0 && o.getReadyAt() != null && Duration.between(o.getReadyAt(), now).getSeconds() >= 30) {
                reasonCode = "NO_RIDER_AVAILABLE";
                summary = "Order is READY and waiting for an available online rider within the dispatch radius.";
            } else {
                reasonCode = "ON_TIME";
                summary = "Order is READY and actively being matched with a nearby rider.";
            }
        } else if (o.getAssignedRiderId() != null) {
            RiderEntity rider = riderRepository.findById(o.getAssignedRiderId()).orElse(null);
            if (rider != null && !locationService.isOnline(rider)) {
                reasonCode = "RIDER_OFFLINE";
                summary = "Assigned rider " + rider.getId() + " has not sent a location ping in over 60 seconds and is marked offline.";
            } else if (o.getStatus() == OrderStatus.PICKED_UP && o.getPickedUpAt() != null
                    && Duration.between(o.getPickedUpAt(), now).toMinutes() >= 25) {
                reasonCode = "SLOW_TRANSIT";
                long mins = Duration.between(o.getPickedUpAt(), now).toMinutes();
                summary = "Order was picked up " + mins + " minute(s) ago and is still in transit.";
            } else {
                reasonCode = "ON_TIME";
                summary = "Order is progressing normally with rider " + o.getAssignedRiderId() + ".";
            }
        } else {
            reasonCode = "ON_TIME";
            summary = "Order is currently in " + o.getStatus().name() + " state with no detected delay.";
        }

        if (!reasonCode.equals(o.getDelayReason())) {
            o.setDelayReason(reasonCode);
            orderRepository.save(o);
        }

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("order_id", orderId);
        res.put("reason_code", reasonCode);
        res.put("summary", summary);
        res.put("status", o.getStatus().name());
        res.put("delayed", !"ON_TIME".equals(reasonCode) && !"ORDER_CANCELLED".equals(reasonCode));
        return new ToolCallResult("classify_delay_reason", args, res);
    }
}

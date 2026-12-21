package com.tomato.dispatch.tracking;

import com.tomato.dispatch.common.GeoUtils;
import com.tomato.dispatch.config.TomatoProperties;
import com.tomato.dispatch.location.LocationUpdateListener;
import com.tomato.dispatch.order.OrderDtos;
import com.tomato.dispatch.order.OrderEntity;
import com.tomato.dispatch.order.OrderRepository;
import com.tomato.dispatch.order.OrderStatus;
import com.tomato.dispatch.order.OrderUpdateListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

@Component
public class RealtimeBroker implements OrderUpdateListener, LocationUpdateListener {

    private static final Logger log = LoggerFactory.getLogger(RealtimeBroker.class);
    private static final Set<OrderStatus> TRACKABLE_RIDER_STATUSES = EnumSet.of(OrderStatus.READY, OrderStatus.PICKED_UP);

    private final ConcurrentHashMap<String, CopyOnWriteArrayList<SseEmitter>> emittersByOrder = new ConcurrentHashMap<>();
    private final OrderRepository orderRepository;
    private final TomatoProperties properties;

    public RealtimeBroker(OrderRepository orderRepository, TomatoProperties properties) {
        this.orderRepository = orderRepository;
        this.properties = properties;
    }

    public SseEmitter subscribe(String orderId, OrderDtos.OrderResponse initialSnapshot) {
        SseEmitter emitter = new SseEmitter(properties.getSse().getTimeoutMs());
        CopyOnWriteArrayList<SseEmitter> list =
                emittersByOrder.computeIfAbsent(orderId, k -> new CopyOnWriteArrayList<>());
        list.add(emitter);

        Runnable cleanup = () -> removeEmitter(orderId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());

        send(orderId, emitter, "snapshot", initialSnapshot);
        return emitter;
    }

    @Override
    public void onOrderUpdated(OrderDtos.OrderResponse order, String eventType) {
        broadcast(order.id(), eventType, order);
    }

    @Override
    public void onRiderLocationUpdated(String riderId, double lat, double lng, Instant timestamp) {
        if (emittersByOrder.isEmpty()) {
            return;
        }
        List<OrderEntity> activeOrders = orderRepository.findByAssignedRiderIdAndStatusIn(riderId, TRACKABLE_RIDER_STATUSES);
        double speed = properties.getRider().getAvgSpeedKmh();

        for (OrderEntity order : activeOrders) {
            if (!emittersByOrder.containsKey(order.getId())) {
                continue;
            }
            int etaSeconds;
            if (order.getStatus() == OrderStatus.PICKED_UP) {
                double remaining = GeoUtils.haversineKm(lat, lng, order.getDropoffLat(), order.getDropoffLng());
                etaSeconds = GeoUtils.estimateEtaSeconds(remaining, speed);
            } else {
                double toPickup = GeoUtils.haversineKm(lat, lng, order.getPickupLat(), order.getPickupLng());
                double toDropoff = GeoUtils.haversineKm(order.getPickupLat(), order.getPickupLng(), order.getDropoffLat(), order.getDropoffLng());
                etaSeconds = GeoUtils.estimateEtaSeconds(toPickup + toDropoff, speed);
            }

            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("order_id", order.getId());
            payload.put("rider_id", riderId);
            payload.put("status", order.getStatus().name());
            payload.put("lat", lat);
            payload.put("lng", lng);
            payload.put("eta_seconds", etaSeconds);
            payload.put("updated_at", timestamp);

            broadcast(order.getId(), "location", payload);
        }
    }

    public void broadcast(String orderId, String eventName, Object data) {
        CopyOnWriteArrayList<SseEmitter> list = emittersByOrder.get(orderId);
        if (list == null || list.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : list) {
            send(orderId, emitter, eventName, data);
        }
    }

    @Scheduled(fixedDelayString = "${tomato.sse.heartbeat-ms:15000}")
    public void sendHeartbeats() {
        if (emittersByOrder.isEmpty()) {
            return;
        }
        Map<String, Object> ping = Map.of("ts", Instant.now().toString());
        for (Map.Entry<String, CopyOnWriteArrayList<SseEmitter>> entry : emittersByOrder.entrySet()) {
            for (SseEmitter emitter : entry.getValue()) {
                send(entry.getKey(), emitter, "heartbeat", ping);
            }
        }
    }

    public int activeSubscriptions() {
        return emittersByOrder.values().stream().mapToInt(List::size).sum();
    }

    private void send(String orderId, SseEmitter emitter, String eventName, Object data) {
        try {
            emitter.send(SseEmitter.event().name(eventName).data(data));
        } catch (IOException | IllegalStateException ex) {
            log.debug("Closing dead SSE emitter for order {}: {}", orderId, ex.getMessage());
            removeEmitter(orderId, emitter);
        }
    }

    private void removeEmitter(String orderId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> list = emittersByOrder.get(orderId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) {
                emittersByOrder.remove(orderId, list);
            }
        }
    }
}

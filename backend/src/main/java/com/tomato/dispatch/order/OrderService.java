package com.tomato.dispatch.order;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomato.dispatch.actor.RestaurantEntity;
import com.tomato.dispatch.actor.RestaurantRepository;
import com.tomato.dispatch.actor.RiderRepository;
import com.tomato.dispatch.auth.AuthPrincipal;
import com.tomato.dispatch.auth.Role;
import com.tomato.dispatch.common.AppException;
import com.tomato.dispatch.common.GeoUtils;
import com.tomato.dispatch.common.IdGenerator;
import com.tomato.dispatch.config.TomatoProperties;
import com.tomato.dispatch.location.RiderLocationService;
import com.tomato.dispatch.location.RiderLocationStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private final OrderRepository orderRepository;
    private final OrderEventRepository orderEventRepository;
    private final IdempotencyRepository idempotencyRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final RiderLocationService locationService;
    private final ObjectProvider<OrderDispatchTrigger> dispatchTriggers;
    private final List<OrderUpdateListener> updateListeners;
    private final TomatoProperties properties;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public OrderService(OrderRepository orderRepository,
                        OrderEventRepository orderEventRepository,
                        IdempotencyRepository idempotencyRepository,
                        RestaurantRepository restaurantRepository,
                        RiderRepository riderRepository,
                        RiderLocationService locationService,
                        ObjectProvider<OrderDispatchTrigger> dispatchTriggers,
                        List<OrderUpdateListener> updateListeners,
                        TomatoProperties properties,
                        ObjectMapper objectMapper,
                        Clock clock) {
        this.orderRepository = orderRepository;
        this.orderEventRepository = orderEventRepository;
        this.idempotencyRepository = idempotencyRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.locationService = locationService;
        this.dispatchTriggers = dispatchTriggers;
        this.updateListeners = updateListeners;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    public record CreateOrderResult(int httpStatus, OrderDtos.OrderResponse body) {}

    @Transactional
    public CreateOrderResult createOrder(AuthPrincipal principal,
                                         String idempotencyKey,
                                         OrderDtos.CreateOrderRequest req) {
        if (principal.role() != Role.CUSTOMER && principal.role() != Role.ADMIN) {
            throw AppException.forbidden("FORBIDDEN", "Only customers or admins can place orders");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw AppException.badRequest("MISSING_IDEMPOTENCY_KEY", "Idempotency-Key header is required");
        }
        if (req.restaurantId() == null || req.restaurantId().isBlank()) {
            throw AppException.badRequest("INVALID_RESTAURANT", "restaurant_id is required");
        }

        String trimmedKey = idempotencyKey.trim();
        String requestHash = hashRequest(req);

        Optional<IdempotencyRecord> existing = idempotencyRepository
                .findById(new IdempotencyRecord.IdempotencyKeyId(principal.actorId(), trimmedKey));
        if (existing.isPresent()) {
            return replayIdempotent(existing.get(), requestHash);
        }

        RestaurantEntity restaurant = restaurantRepository.findById(req.restaurantId())
                .orElseThrow(() -> AppException.notFound("RESTAURANT_NOT_FOUND", "Restaurant not found: " + req.restaurantId()));

        List<Map<String, Object>> normalizedItems = new ArrayList<>();
        BigDecimal computedTotal = BigDecimal.ZERO;
        if (req.items() != null && !req.items().isEmpty()) {
            for (OrderDtos.OrderItemInput item : req.items()) {
                BigDecimal price = item.resolvePrice();
                int qty = item.resolveQuantity();
                if (price.compareTo(BigDecimal.ZERO) < 0) {
                    throw AppException.badRequest("INVALID_ITEM_PRICE", "Item price cannot be negative");
                }
                BigDecimal lineTotal = price.multiply(BigDecimal.valueOf(qty));
                computedTotal = computedTotal.add(lineTotal);
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", item.name() != null && !item.name().isBlank() ? item.name() : "Item");
                m.put("price", price.setScale(2, RoundingMode.HALF_UP));
                m.put("quantity", qty);
                normalizedItems.add(m);
            }
        }

        if (computedTotal.compareTo(BigDecimal.ZERO) <= 0 && req.total() != null && req.total().compareTo(BigDecimal.ZERO) > 0) {
            computedTotal = req.total();
        }
        computedTotal = computedTotal.setScale(2, RoundingMode.HALF_UP);
        if (computedTotal.compareTo(BigDecimal.ZERO) <= 0) {
            throw AppException.badRequest("INVALID_TOTAL", "Order total must be greater than zero");
        }

        double pickupLat = (req.pickup() != null && req.pickup().lat() != null) ? req.pickup().lat() : restaurant.getLat();
        double pickupLng = (req.pickup() != null && req.pickup().lng() != null) ? req.pickup().lng() : restaurant.getLng();
        double dropoffLat = (req.dropoff() != null && req.dropoff().lat() != null) ? req.dropoff().lat() : pickupLat + 0.015;
        double dropoffLng = (req.dropoff() != null && req.dropoff().lng() != null) ? req.dropoff().lng() : pickupLng + 0.015;

        Instant now = clock.instant();
        String orderId = IdGenerator.prefixed("ord");

        OrderEntity order = new OrderEntity();
        order.setId(orderId);
        order.setCustomerId(principal.actorId());
        order.setRestaurantId(restaurant.getId());
        order.setStatus(OrderStatus.PLACED);
        order.setPaymentStatus(PaymentStatus.PENDING);
        order.setTotal(computedTotal);
        order.setCurrency(req.currency() != null && !req.currency().isBlank() ? req.currency().toUpperCase() : "INR");
        order.setItemsJson(toJson(normalizedItems));
        order.setPickupLat(pickupLat);
        order.setPickupLng(pickupLng);
        order.setDropoffLat(dropoffLat);
        order.setDropoffLng(dropoffLng);
        order.setPlacedAt(now);

        orderRepository.save(order);
        recordEvent(orderId, "ORDER_PLACED", null, OrderStatus.PLACED.name(), principal.actorId(), principal.role().name(), null, now);

        OrderDtos.OrderResponse response = toResponse(order);
        String serialized = toJson(response);

        try {
            idempotencyRepository.saveAndFlush(new IdempotencyRecord(
                    principal.actorId(),
                    trimmedKey,
                    requestHash,
                    HttpStatus.CREATED.value(),
                    serialized,
                    orderId,
                    now
            ));
        } catch (DataIntegrityViolationException dup) {
            IdempotencyRecord raced = idempotencyRepository
                    .findById(new IdempotencyRecord.IdempotencyKeyId(principal.actorId(), trimmedKey))
                    .orElseThrow(() -> dup);
            return replayIdempotent(raced, requestHash);
        }

        notifyListenersAfterCommit(response, "status");
        return new CreateOrderResult(HttpStatus.CREATED.value(), response);
    }

    public OrderDtos.OrderResponse getOrder(String orderId, AuthPrincipal principal) {
        OrderEntity order = orderRepository.findById(orderId)
                .orElseThrow(() -> AppException.notFound("ORDER_NOT_FOUND", "Order not found: " + orderId));
        assertCanViewOrder(order, principal);
        return toResponse(order);
    }

    public OrderDtos.OrderResponse getOrderInternal(String orderId) {
        OrderEntity order = orderRepository.findById(orderId)
                .orElseThrow(() -> AppException.notFound("ORDER_NOT_FOUND", "Order not found: " + orderId));
        return toResponse(order);
    }

    public void assertCanViewOrder(OrderEntity order, AuthPrincipal principal) {
        if (principal.isAdmin()) {
            return;
        }
        boolean allowed = switch (principal.role()) {
            case CUSTOMER -> order.getCustomerId().equals(principal.actorId()) || order.getCustomerId().equals(principal.userId());
            case RESTAURANT -> order.getRestaurantId().equals(principal.actorId());
            case RIDER -> principal.actorId().equals(order.getAssignedRiderId());
            case ADMIN -> true;
        };
        if (!allowed) {
            throw AppException.forbidden("FORBIDDEN", "You do not have access to this order");
        }
    }

    @Transactional
    public OrderDtos.OrderResponse transitionStatus(String orderId,
                                                    OrderDtos.UpdateOrderStatusRequest req,
                                                    AuthPrincipal principal) {
        if (req.status() == null) {
            throw AppException.badRequest("INVALID_STATUS", "status is required");
        }

        OrderEntity order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> AppException.notFound("ORDER_NOT_FOUND", "Order not found: " + orderId));

        OrderStatus current = order.getStatus();
        OrderStatus target = req.status();

        if (!current.canTransitionTo(target)) {
            throw AppException.conflict(
                    "INVALID_STATE_TRANSITION",
                    "Cannot transition order from " + current + " to " + target
            );
        }

        assertRoleForTransition(order, target, principal);

        // M6: Payment must succeed before order can be ACCEPTED
        if (target == OrderStatus.ACCEPTED && order.getPaymentStatus() != PaymentStatus.SUCCEEDED) {
            throw AppException.conflict(
                    "PAYMENT_REQUIRED",
                    "Order cannot be accepted before payment has succeeded (current payment_status: " + order.getPaymentStatus() + ")"
            );
        }

        Instant now = clock.instant();
        order.setStatus(target);

        boolean releaseRider = false;
        boolean enqueueDispatch = false;
        boolean cancelOffers = false;

        switch (target) {
            case ACCEPTED -> order.setAcceptedAt(now);
            case READY -> {
                order.setReadyAt(now);
                enqueueDispatch = true;
            }
            case PICKED_UP -> {
                order.setPickedUpAt(now);
                cancelOffers = true;
            }
            case DELIVERED -> {
                order.setDeliveredAt(now);
                releaseRider = order.getAssignedRiderId() != null;
            }
            case CANCELLED -> {
                order.setCancelledAt(now);
                cancelOffers = true;
                releaseRider = order.getAssignedRiderId() != null;
            }
            default -> {}
        }

        orderRepository.save(order);

        if (releaseRider && order.getAssignedRiderId() != null) {
            riderRepository.decrementLoad(order.getAssignedRiderId());
        }

        Map<String, Object> payload = req.reason() != null ? Map.of("reason", req.reason()) : null;
        recordEvent(orderId, "STATUS_CHANGED", current.name(), target.name(),
                principal.actorId(), principal.role().name(), payload, now);

        OrderDtos.OrderResponse response = toResponse(order);

        if (cancelOffers) {
            dispatchTriggers.orderedStream().forEach(trigger -> trigger.cancelPendingOffers(orderId));
        }
        if (enqueueDispatch) {
            runAfterCommit(() -> dispatchTriggers.orderedStream()
                    .forEach(trigger -> trigger.enqueueOrderForDispatch(orderId, 1)));
        }
        notifyListenersAfterCommit(response, "status");
        return response;
    }

    @Transactional
    public boolean markPaymentSucceeded(String orderId, BigDecimal amount) {
        OrderEntity order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> AppException.notFound("ORDER_NOT_FOUND", "Order not found: " + orderId));
        if (order.getPaymentStatus() == PaymentStatus.SUCCEEDED) {
            return false;
        }
        if (amount != null && amount.compareTo(BigDecimal.ZERO) > 0 && order.getTotal().compareTo(amount) != 0) {
            log.warn("Payment amount {} differs from order {} total {}", amount, orderId, order.getTotal());
        }
        Instant now = clock.instant();
        order.setPaymentStatus(PaymentStatus.SUCCEEDED);
        order.setPaidAmount(amount != null ? amount.setScale(2, RoundingMode.HALF_UP) : order.getTotal());
        orderRepository.save(order);

        recordEvent(orderId, "PAYMENT_SUCCEEDED", order.getStatus().name(), order.getStatus().name(),
                "payment_webhook", "SYSTEM",
                Map.of("amount", order.getPaidAmount()), now);

        OrderDtos.OrderResponse response = toResponse(order);
        notifyListenersAfterCommit(response, "payment");
        return true;
    }

    public void notifyOrderUpdated(String orderId, String eventType) {
        orderRepository.findById(orderId).ifPresent(order -> {
            OrderDtos.OrderResponse response = toResponse(order);
            for (OrderUpdateListener listener : updateListeners) {
                try {
                    listener.onOrderUpdated(response, eventType);
                } catch (Exception ex) {
                    log.debug("Order update listener failed for {}: {}", orderId, ex.getMessage());
                }
            }
        });
    }

    public void recordSystemEvent(String orderId, String eventType, String status, Map<String, Object> payload) {
        recordEvent(orderId, eventType, status, status, "dispatch_worker", "SYSTEM", payload, clock.instant());
    }

    public OrderDtos.OrderResponse toResponse(OrderEntity order) {
        OrderDtos.RiderLocationDto riderLocDto = null;
        Integer etaSeconds = null;

        if (order.getAssignedRiderId() != null) {
            Optional<RiderLocationStore.RiderLocation> locOpt = locationService.getCurrentLocation(order.getAssignedRiderId());
            if (locOpt.isPresent()) {
                RiderLocationStore.RiderLocation loc = locOpt.get();
                riderLocDto = OrderDtos.RiderLocationDto.from(loc);
                etaSeconds = computeEtaSeconds(order, loc);
            }
        }
        if (etaSeconds == null && !order.getStatus().isTerminal()) {
            double tripKm = GeoUtils.haversineKm(order.getPickupLat(), order.getPickupLng(), order.getDropoffLat(), order.getDropoffLng());
            int travelSec = GeoUtils.estimateEtaSeconds(tripKm, properties.getRider().getAvgSpeedKmh());
            int prepBuffer = switch (order.getStatus()) {
                case PLACED -> 600;
                case ACCEPTED -> 420;
                case READY -> 180;
                default -> 0;
            };
            etaSeconds = travelSec + prepBuffer;
        }

        List<Map<String, Object>> items = parseItems(order.getItemsJson());

        return new OrderDtos.OrderResponse(
                order.getId(),
                order.getCustomerId(),
                order.getRestaurantId(),
                order.getAssignedRiderId(),
                order.getStatus(),
                order.getPaymentStatus(),
                order.getTotal().setScale(2, RoundingMode.HALF_UP),
                order.getPaidAmount() != null ? order.getPaidAmount().setScale(2, RoundingMode.HALF_UP) : null,
                order.getCurrency(),
                new OrderDtos.GeoPoint(order.getPickupLat(), order.getPickupLng()),
                new OrderDtos.GeoPoint(order.getDropoffLat(), order.getDropoffLng()),
                riderLocDto,
                etaSeconds,
                order.getDelayReason(),
                order.getPlacedAt(),
                order.getAcceptedAt(),
                order.getReadyAt(),
                order.getPickedUpAt(),
                order.getDeliveredAt(),
                order.getCancelledAt(),
                items
        );
    }

    public Integer computeEtaSeconds(OrderEntity order, RiderLocationStore.RiderLocation riderLoc) {
        if (order.getStatus().isTerminal()) {
            return 0;
        }
        double speed = properties.getRider().getAvgSpeedKmh();
        if (order.getStatus() == OrderStatus.PICKED_UP) {
            double remaining = GeoUtils.haversineKm(riderLoc.lat(), riderLoc.lng(), order.getDropoffLat(), order.getDropoffLng());
            return GeoUtils.estimateEtaSeconds(remaining, speed);
        }
        double toPickup = GeoUtils.haversineKm(riderLoc.lat(), riderLoc.lng(), order.getPickupLat(), order.getPickupLng());
        double toDropoff = GeoUtils.haversineKm(order.getPickupLat(), order.getPickupLng(), order.getDropoffLat(), order.getDropoffLng());
        return GeoUtils.estimateEtaSeconds(toPickup + toDropoff, speed);
    }

    private void assertRoleForTransition(OrderEntity order, OrderStatus target, AuthPrincipal principal) {
        if (principal.isAdmin()) {
            return;
        }
        switch (target) {
            case ACCEPTED, READY -> {
                if (principal.role() != Role.RESTAURANT || !order.getRestaurantId().equals(principal.actorId())) {
                    throw AppException.forbidden("FORBIDDEN", "Only the order's restaurant or an admin can transition to " + target);
                }
            }
            case PICKED_UP, DELIVERED -> {
                if (principal.role() != Role.RIDER || !principal.actorId().equals(order.getAssignedRiderId())) {
                    throw AppException.forbidden("FORBIDDEN", "Only the assigned rider or an admin can transition to " + target);
                }
            }
            case CANCELLED -> {
                boolean isCustomer = principal.role() == Role.CUSTOMER
                        && (order.getCustomerId().equals(principal.actorId()) || order.getCustomerId().equals(principal.userId()));
                boolean isRestaurant = principal.role() == Role.RESTAURANT
                        && order.getRestaurantId().equals(principal.actorId());
                if (isCustomer && order.getStatus() != OrderStatus.PLACED) {
                    throw AppException.forbidden("CANCEL_NOT_ALLOWED", "Customers may only cancel orders while PLACED");
                }
                if (!isCustomer && !isRestaurant) {
                    throw AppException.forbidden("FORBIDDEN", "You are not allowed to cancel this order");
                }
            }
            default -> throw AppException.forbidden("FORBIDDEN", "Transition not allowed for role " + principal.role());
        }
    }

    private CreateOrderResult replayIdempotent(IdempotencyRecord record, String requestHash) {
        if (!record.getRequestHash().equals(requestHash)) {
            throw AppException.conflict("IDEMPOTENCY_KEY_REUSED", "Idempotency-Key was already used with a different request payload");
        }
        try {
            OrderDtos.OrderResponse body = objectMapper.readValue(record.getResponseBody(), OrderDtos.OrderResponse.class);
            return new CreateOrderResult(HttpStatus.OK.value(), body);
        } catch (Exception ex) {
            OrderEntity order = orderRepository.findById(record.getOrderId())
                    .orElseThrow(() -> AppException.conflict("IDEMPOTENCY_REPLAY_FAILED", "Could not replay idempotent response"));
            return new CreateOrderResult(HttpStatus.OK.value(), toResponse(order));
        }
    }

    private void recordEvent(String orderId, String eventType, String fromStatus, String toStatus,
                             String actorId, String actorRole, Map<String, Object> payload, Instant now) {
        String payloadJson = payload != null ? toJson(payload) : null;
        orderEventRepository.save(new OrderEventEntity(
                IdGenerator.prefixed("evt"),
                orderId,
                eventType,
                fromStatus,
                toStatus,
                actorId,
                actorRole,
                payloadJson,
                now
        ));
    }

    private void notifyListenersAfterCommit(OrderDtos.OrderResponse response, String eventType) {
        runAfterCommit(() -> {
            for (OrderUpdateListener listener : updateListeners) {
                try {
                    listener.onOrderUpdated(response, eventType);
                } catch (Exception ex) {
                    log.debug("Order update listener failed for {}: {}", response.id(), ex.getMessage());
                }
            }
        });
    }

    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private String hashRequest(Object obj) {
        try {
            byte[] bytes = objectMapper.writeValueAsBytes(obj);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(bytes);
            return HexFormat.of().formatHex(digest);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to hash request", ex);
        }
    }

    private String toJson(Object obj) {
        try {
            return objectMapper.writeValueAsString(obj);
        } catch (Exception ex) {
            return "[]";
        }
    }

    private List<Map<String, Object>> parseItems(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }
}

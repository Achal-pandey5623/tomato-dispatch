package com.tomato.dispatch.order;

import com.tomato.dispatch.location.RiderLocationStore;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

public final class OrderDtos {

    private OrderDtos() {}

    public record GeoPoint(Double lat, Double lng) {}

    public record OrderItemInput(
            String name,
            BigDecimal price,
            BigDecimal unitPrice,
            Integer quantity,
            Integer qty
    ) {
        public BigDecimal resolvePrice() {
            if (price != null) return price;
            if (unitPrice != null) return unitPrice;
            return BigDecimal.ZERO;
        }

        public int resolveQuantity() {
            if (quantity != null && quantity > 0) return quantity;
            if (qty != null && qty > 0) return qty;
            return 1;
        }
    }

    public record CreateOrderRequest(
            String restaurantId,
            List<OrderItemInput> items,
            BigDecimal total,
            String currency,
            GeoPoint pickup,
            GeoPoint dropoff
    ) {}

    public record UpdateOrderStatusRequest(
            OrderStatus status,
            String reason
    ) {}

    public record RiderLocationDto(double lat, double lng, Instant updatedAt) {
        public static RiderLocationDto from(RiderLocationStore.RiderLocation loc) {
            return new RiderLocationDto(loc.lat(), loc.lng(), loc.updatedAt());
        }
    }

    public record OrderResponse(
            String id,
            String customerId,
            String restaurantId,
            String assignedRiderId,
            OrderStatus status,
            PaymentStatus paymentStatus,
            BigDecimal total,
            BigDecimal paidAmount,
            String currency,
            GeoPoint pickup,
            GeoPoint dropoff,
            RiderLocationDto riderLocation,
            Integer etaSeconds,
            String delayReason,
            Instant placedAt,
            Instant acceptedAt,
            Instant readyAt,
            Instant pickedUpAt,
            Instant deliveredAt,
            Instant cancelledAt,
            List<Map<String, Object>> items
    ) {}
}

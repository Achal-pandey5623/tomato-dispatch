package com.tomato.dispatch.dispatch;

import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(name = "dispatch_offers")
public class DispatchOfferEntity {

    @Id
    private String id;

    @Column(name = "order_id", nullable = false)
    private String orderId;

    @Column(name = "rider_id", nullable = false)
    private String riderId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private OfferStatus status;

    @Column(name = "distance_km", nullable = false)
    private double distanceKm;

    @Column(nullable = false)
    private double score;

    @Column(name = "batch_order", nullable = false)
    private boolean batchOrder;

    @Column(name = "offered_at", nullable = false)
    private Instant offeredAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "responded_at")
    private Instant respondedAt;

    @Column(name = "accepted_order_guard", unique = true)
    private String acceptedOrderGuard;

    public DispatchOfferEntity() {}

    public DispatchOfferEntity(String id, String orderId, String riderId, OfferStatus status,
                               double distanceKm, double score, boolean batchOrder,
                               Instant offeredAt, Instant expiresAt) {
        this.id = id;
        this.orderId = orderId;
        this.riderId = riderId;
        this.status = status;
        this.distanceKm = distanceKm;
        this.score = score;
        this.batchOrder = batchOrder;
        this.offeredAt = offeredAt;
        this.expiresAt = expiresAt;
    }

    public String getId() { return id; }
    public String getOrderId() { return orderId; }
    public String getRiderId() { return riderId; }
    public OfferStatus getStatus() { return status; }
    public void setStatus(OfferStatus status) { this.status = status; }
    public double getDistanceKm() { return distanceKm; }
    public double getScore() { return score; }
    public boolean isBatchOrder() { return batchOrder; }
    public Instant getOfferedAt() { return offeredAt; }
    public Instant getExpiresAt() { return expiresAt; }
    public Instant getRespondedAt() { return respondedAt; }
    public void setRespondedAt(Instant respondedAt) { this.respondedAt = respondedAt; }
    public String getAcceptedOrderGuard() { return acceptedOrderGuard; }
    public void setAcceptedOrderGuard(String acceptedOrderGuard) { this.acceptedOrderGuard = acceptedOrderGuard; }
}

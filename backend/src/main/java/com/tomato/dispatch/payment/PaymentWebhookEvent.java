package com.tomato.dispatch.payment;

import jakarta.persistence.*;

import java.math.BigDecimal;
import java.time.Instant;

@Entity
@Table(name = "payment_webhook_events")
public class PaymentWebhookEvent {

    @Id
    @Column(name = "event_id", length = 128)
    private String eventId;

    @Column(name = "event_type", nullable = false, length = 64)
    private String eventType;

    @Column(name = "order_id", length = 64)
    private String orderId;

    @Column(precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "raw_payload", nullable = false, columnDefinition = "TEXT")
    private String rawPayload;

    @Column(name = "processed_at", nullable = false)
    private Instant processedAt;

    public PaymentWebhookEvent() {}

    public PaymentWebhookEvent(String eventId, String eventType, String orderId,
                               BigDecimal amount, String rawPayload, Instant processedAt) {
        this.eventId = eventId;
        this.eventType = eventType;
        this.orderId = orderId;
        this.amount = amount;
        this.rawPayload = rawPayload;
        this.processedAt = processedAt;
    }

    public String getEventId() { return eventId; }
    public String getEventType() { return eventType; }
    public String getOrderId() { return orderId; }
    public BigDecimal getAmount() { return amount; }
    public String getRawPayload() { return rawPayload; }
    public Instant getProcessedAt() { return processedAt; }
}

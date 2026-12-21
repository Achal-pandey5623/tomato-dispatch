package com.tomato.dispatch.order;

import jakarta.persistence.*;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "idempotency_keys")
@IdClass(IdempotencyRecord.IdempotencyKeyId.class)
public class IdempotencyRecord {

    @Id
    @Column(name = "actor_id", nullable = false)
    private String actorId;

    @Id
    @Column(name = "idem_key", nullable = false)
    private String idemKey;

    @Column(name = "request_hash", nullable = false)
    private String requestHash;

    @Column(name = "response_status", nullable = false)
    private int responseStatus;

    @Column(name = "response_body", nullable = false, columnDefinition = "TEXT")
    private String responseBody;

    @Column(name = "order_id")
    private String orderId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public IdempotencyRecord() {}

    public IdempotencyRecord(String actorId, String idemKey, String requestHash, int responseStatus,
                             String responseBody, String orderId, Instant createdAt) {
        this.actorId = actorId;
        this.idemKey = idemKey;
        this.requestHash = requestHash;
        this.responseStatus = responseStatus;
        this.responseBody = responseBody;
        this.orderId = orderId;
        this.createdAt = createdAt;
    }

    public String getActorId() { return actorId; }
    public String getIdemKey() { return idemKey; }
    public String getRequestHash() { return requestHash; }
    public int getResponseStatus() { return responseStatus; }
    public String getResponseBody() { return responseBody; }
    public String getOrderId() { return orderId; }
    public Instant getCreatedAt() { return createdAt; }

    public static class IdempotencyKeyId implements Serializable {
        private String actorId;
        private String idemKey;

        public IdempotencyKeyId() {}

        public IdempotencyKeyId(String actorId, String idemKey) {
            this.actorId = actorId;
            this.idemKey = idemKey;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof IdempotencyKeyId that)) return false;
            return Objects.equals(actorId, that.actorId) && Objects.equals(idemKey, that.idemKey);
        }

        @Override
        public int hashCode() {
            return Objects.hash(actorId, idemKey);
        }
    }
}

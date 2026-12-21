package com.tomato.dispatch.dispatch;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

@Entity
@Table(name = "dispatch_queue_jobs")
public class DispatchQueueJobEntity {

    @Id
    private String id;

    private String orderId;
    private int attempt;
    private String status;
    private Instant availableAt;
    private Instant createdAt;

    public DispatchQueueJobEntity() {}

    public DispatchQueueJobEntity(String id, String orderId, int attempt, String status,
                                  Instant availableAt, Instant createdAt) {
        this.id = id;
        this.orderId = orderId;
        this.attempt = attempt;
        this.status = status;
        this.availableAt = availableAt;
        this.createdAt = createdAt;
    }

    public String getId() { return id; }
    public String getOrderId() { return orderId; }
    public int getAttempt() { return attempt; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Instant getAvailableAt() { return availableAt; }
    public Instant getCreatedAt() { return createdAt; }
}

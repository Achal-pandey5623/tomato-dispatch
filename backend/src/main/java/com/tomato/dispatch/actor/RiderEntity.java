package com.tomato.dispatch.actor;

import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(name = "riders")
public class RiderEntity {

    @Id
    private String id;

    @Column(name = "user_id", nullable = false, unique = true)
    private String userId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private int capacity;

    @Column(name = "active_load", nullable = false)
    private int activeLoad;

    @Column(nullable = false)
    private boolean online;

    @Column(name = "last_lat")
    private Double lastLat;

    @Column(name = "last_lng")
    private Double lastLng;

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    @Version
    private long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public RiderEntity() {}

    public RiderEntity(String id, String userId, String name, int capacity, boolean online,
                       Double lastLat, Double lastLng, Instant lastSeenAt, Instant createdAt) {
        this.id = id;
        this.userId = userId;
        this.name = name;
        this.capacity = capacity;
        this.activeLoad = 0;
        this.online = online;
        this.lastLat = lastLat;
        this.lastLng = lastLng;
        this.lastSeenAt = lastSeenAt;
        this.createdAt = createdAt;
    }

    public String getId() { return id; }
    public String getUserId() { return userId; }
    public String getName() { return name; }
    public int getCapacity() { return capacity; }
    public int getActiveLoad() { return activeLoad; }
    public void setActiveLoad(int activeLoad) { this.activeLoad = activeLoad; }
    public boolean isOnline() { return online; }
    public void setOnline(boolean online) { this.online = online; }
    public Double getLastLat() { return lastLat; }
    public void setLastLat(Double lastLat) { this.lastLat = lastLat; }
    public Double getLastLng() { return lastLng; }
    public void setLastLng(Double lastLng) { this.lastLng = lastLng; }
    public Instant getLastSeenAt() { return lastSeenAt; }
    public void setLastSeenAt(Instant lastSeenAt) { this.lastSeenAt = lastSeenAt; }
    public long getVersion() { return version; }
    public Instant getCreatedAt() { return createdAt; }
}

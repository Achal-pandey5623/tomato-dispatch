package com.tomato.dispatch.actor;

import jakarta.persistence.*;

import java.time.Instant;

@Entity
@Table(name = "restaurants")
public class RestaurantEntity {

    @Id
    private String id;

    @Column(name = "owner_user_id", nullable = false)
    private String ownerUserId;

    @Column(nullable = false)
    private String name;

    @Column(nullable = false)
    private double lat;

    @Column(nullable = false)
    private double lng;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    public RestaurantEntity() {}

    public RestaurantEntity(String id, String ownerUserId, String name, double lat, double lng, Instant createdAt) {
        this.id = id;
        this.ownerUserId = ownerUserId;
        this.name = name;
        this.lat = lat;
        this.lng = lng;
        this.createdAt = createdAt;
    }

    public String getId() { return id; }
    public String getOwnerUserId() { return ownerUserId; }
    public String getName() { return name; }
    public double getLat() { return lat; }
    public double getLng() { return lng; }
    public Instant getCreatedAt() { return createdAt; }
}

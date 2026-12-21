package com.tomato.dispatch.location;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface RiderLocationStore {

    record RiderLocation(String riderId, double lat, double lng, Instant updatedAt) {}

    record NearbyRider(String riderId, double lat, double lng, double distanceKm, Instant updatedAt) {}

    void upsert(String riderId, double lat, double lng, Instant timestamp);

    Optional<RiderLocation> get(String riderId);

    List<NearbyRider> findNearby(double lat, double lng, double radiusKm, Instant minSeenAt);

    void remove(String riderId);

    List<String> evictStale(Instant cutoff);
}

package com.tomato.dispatch.location;

import com.tomato.dispatch.common.GeoUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
@ConditionalOnProperty(name = "tomato.dispatch.redis-enabled", havingValue = "false", matchIfMissing = true)
public class InMemoryGeoLocationStore implements RiderLocationStore {

    private final ConcurrentHashMap<String, RiderLocation> locations = new ConcurrentHashMap<>();

    @Override
    public void upsert(String riderId, double lat, double lng, Instant timestamp) {
        locations.put(riderId, new RiderLocation(riderId, lat, lng, timestamp));
    }

    @Override
    public Optional<RiderLocation> get(String riderId) {
        return Optional.ofNullable(locations.get(riderId));
    }

    @Override
    public List<NearbyRider> findNearby(double lat, double lng, double radiusKm, Instant minSeenAt) {
        List<NearbyRider> results = new ArrayList<>();
        for (RiderLocation loc : locations.values()) {
            if (loc.updatedAt().isBefore(minSeenAt)) {
                continue;
            }
            double dist = GeoUtils.haversineKm(lat, lng, loc.lat(), loc.lng());
            if (dist <= radiusKm) {
                results.add(new NearbyRider(loc.riderId(), loc.lat(), loc.lng(), dist, loc.updatedAt()));
            }
        }
        results.sort(Comparator.comparingDouble(NearbyRider::distanceKm));
        return results;
    }

    @Override
    public void remove(String riderId) {
        locations.remove(riderId);
    }

    @Override
    public List<String> evictStale(Instant cutoff) {
        List<String> evicted = new ArrayList<>();
        for (Map.Entry<String, RiderLocation> entry : locations.entrySet()) {
            if (entry.getValue().updatedAt().isBefore(cutoff)) {
                if (locations.remove(entry.getKey(), entry.getValue())) {
                    evicted.add(entry.getKey());
                }
            }
        }
        return evicted;
    }
}

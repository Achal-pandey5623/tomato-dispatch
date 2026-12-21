package com.tomato.dispatch.location;

import com.tomato.dispatch.actor.RiderEntity;
import com.tomato.dispatch.actor.RiderRepository;
import com.tomato.dispatch.common.AppException;
import com.tomato.dispatch.config.TomatoProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Service
public class RiderLocationService {

    private static final Logger log = LoggerFactory.getLogger(RiderLocationService.class);

    private final RiderRepository riderRepository;
    private final RiderLocationStore locationStore;
    private final List<LocationUpdateListener> listeners;
    private final TomatoProperties properties;
    private final Clock clock;

    public RiderLocationService(RiderRepository riderRepository,
                                RiderLocationStore locationStore,
                                List<LocationUpdateListener> listeners,
                                TomatoProperties properties,
                                Clock clock) {
        this.riderRepository = riderRepository;
        this.locationStore = locationStore;
        this.listeners = listeners;
        this.properties = properties;
        this.clock = clock;
    }

    @Transactional
    public RiderLocationStore.RiderLocation ingestLocation(String riderId, double lat, double lng, Instant providedAt) {
        if (lat < -90 || lat > 90 || lng < -180 || lng > 180) {
            throw AppException.badRequest("INVALID_COORDINATES", "Latitude must be [-90,90] and longitude [-180,180]");
        }
        RiderEntity rider = riderRepository.findById(riderId)
                .orElseThrow(() -> AppException.notFound("RIDER_NOT_FOUND", "Rider not found: " + riderId));

        Instant now = clock.instant();
        Instant seenAt = (providedAt != null && !providedAt.isAfter(now.plusSeconds(30))) ? providedAt : now;

        riderRepository.updateLocation(rider.getId(), lat, lng, seenAt);
        locationStore.upsert(rider.getId(), lat, lng, seenAt);

        for (LocationUpdateListener listener : listeners) {
            try {
                listener.onRiderLocationUpdated(rider.getId(), lat, lng, seenAt);
            } catch (Exception ex) {
                log.debug("Location listener error for rider {}: {}", rider.getId(), ex.getMessage());
            }
        }
        return new RiderLocationStore.RiderLocation(rider.getId(), lat, lng, seenAt);
    }

    public Optional<RiderLocationStore.RiderLocation> getCurrentLocation(String riderId) {
        return locationStore.get(riderId).or(() ->
                riderRepository.findById(riderId)
                        .filter(r -> r.getLastLat() != null && r.getLastLng() != null && r.getLastSeenAt() != null)
                        .map(r -> new RiderLocationStore.RiderLocation(r.getId(), r.getLastLat(), r.getLastLng(), r.getLastSeenAt()))
        );
    }

    public List<RiderLocationStore.NearbyRider> findNearbyOnline(double lat, double lng, double radiusKm) {
        Instant cutoff = clock.instant().minusSeconds(properties.getRider().getOfflineAfterSeconds());
        return locationStore.findNearby(lat, lng, radiusKm, cutoff);
    }

    public boolean isOnline(RiderEntity rider) {
        Instant cutoff = clock.instant().minusSeconds(properties.getRider().getOfflineAfterSeconds());
        return rider.isOnline() && rider.getLastSeenAt() != null && !rider.getLastSeenAt().isBefore(cutoff);
    }

    @Scheduled(fixedDelayString = "${tomato.rider.offline-sweep-ms:5000}")
    @Transactional
    public int sweepOfflineRiders() {
        Instant cutoff = clock.instant().minusSeconds(properties.getRider().getOfflineAfterSeconds());
        int marked = riderRepository.markStaleRidersOffline(cutoff);
        List<String> evicted = locationStore.evictStale(cutoff);
        if (marked > 0 || !evicted.isEmpty()) {
            log.info("Offline sweep marked {} rider(s) offline and evicted {} stale geo entry(ies)", marked, evicted.size());
        }
        return marked;
    }
}

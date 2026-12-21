package com.tomato.dispatch.location;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;

@Component
@ConditionalOnProperty(name = "tomato.dispatch.redis-enabled", havingValue = "true")
public class RedisGeoLocationStore implements RiderLocationStore {

    private static final String GEO_KEY = "riders:geo";
    private static final String SEEN_KEY = "riders:seen";

    private final StringRedisTemplate redisTemplate;

    public RedisGeoLocationStore(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public void upsert(String riderId, double lat, double lng, Instant timestamp) {
        redisTemplate.opsForGeo().add(GEO_KEY, new Point(lng, lat), riderId);
        redisTemplate.opsForZSet().add(SEEN_KEY, riderId, timestamp.toEpochMilli());
    }

    @Override
    public Optional<RiderLocation> get(String riderId) {
        List<Point> points = redisTemplate.opsForGeo().position(GEO_KEY, riderId);
        if (points == null || points.isEmpty() || points.get(0) == null) {
            return Optional.empty();
        }
        Double seenMs = redisTemplate.opsForZSet().score(SEEN_KEY, riderId);
        if (seenMs == null) {
            return Optional.empty();
        }
        Point pt = points.get(0);
        return Optional.of(new RiderLocation(riderId, pt.getY(), pt.getX(), Instant.ofEpochMilli(seenMs.longValue())));
    }

    @Override
    public List<NearbyRider> findNearby(double lat, double lng, double radiusKm, Instant minSeenAt) {
        Circle circle = new Circle(new Point(lng, lat), new Distance(radiusKm, Metrics.KILOMETERS));
        RedisGeoCommands.GeoRadiusCommandArgs args = RedisGeoCommands.GeoRadiusCommandArgs.newGeoRadiusArgs()
                .includeDistance()
                .includeCoordinates()
                .sortAscending();

        GeoResults<RedisGeoCommands.GeoLocation<String>> raw =
                redisTemplate.opsForGeo().radius(GEO_KEY, circle, args);
        if (raw == null) {
            return List.of();
        }

        List<NearbyRider> results = new ArrayList<>();
        for (GeoResult<RedisGeoCommands.GeoLocation<String>> res : raw.getContent()) {
            String riderId = res.getContent().getName();
            Double seenMs = redisTemplate.opsForZSet().score(SEEN_KEY, riderId);
            if (seenMs == null || seenMs < minSeenAt.toEpochMilli()) {
                continue;
            }
            Point pt = res.getContent().getPoint();
            double distKm = res.getDistance() != null ? res.getDistance().getValue() : 0.0;
            results.add(new NearbyRider(riderId, pt.getY(), pt.getX(), distKm, Instant.ofEpochMilli(seenMs.longValue())));
        }
        results.sort(Comparator.comparingDouble(NearbyRider::distanceKm));
        return results;
    }

    @Override
    public void remove(String riderId) {
        redisTemplate.opsForGeo().remove(GEO_KEY, riderId);
        redisTemplate.opsForZSet().remove(SEEN_KEY, riderId);
    }

    @Override
    public List<String> evictStale(Instant cutoff) {
        Set<String> stale = redisTemplate.opsForZSet().rangeByScore(SEEN_KEY, 0, cutoff.toEpochMilli() - 1);
        if (stale == null || stale.isEmpty()) {
            return List.of();
        }
        List<String> evicted = new ArrayList<>(stale);
        redisTemplate.opsForGeo().remove(GEO_KEY, evicted.toArray(new String[0]));
        redisTemplate.opsForZSet().remove(SEEN_KEY, evicted.toArray(new Object[0]));
        return evicted;
    }
}

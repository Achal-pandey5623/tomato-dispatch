package com.tomato.dispatch.actor;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface RiderRepository extends JpaRepository<RiderEntity, String> {

    Optional<RiderEntity> findByUserId(String userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM RiderEntity r WHERE r.id = :id")
    Optional<RiderEntity> findByIdForUpdate(@Param("id") String id);

    @Query("SELECT r FROM RiderEntity r WHERE r.online = true AND r.lastSeenAt >= :cutoff AND r.activeLoad < r.capacity")
    List<RiderEntity> findAvailableOnlineRiders(@Param("cutoff") Instant cutoff);

    @Query("SELECT r FROM RiderEntity r WHERE r.online = true AND (r.lastSeenAt IS NULL OR r.lastSeenAt < :cutoff)")
    List<RiderEntity> findStaleOnlineRiders(@Param("cutoff") Instant cutoff);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RiderEntity r SET r.activeLoad = r.activeLoad + 1 WHERE r.id = :id AND r.activeLoad < r.capacity")
    int tryIncrementLoad(@Param("id") String id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RiderEntity r SET r.activeLoad = r.activeLoad - 1 WHERE r.id = :id AND r.activeLoad > 0")
    int decrementLoad(@Param("id") String id);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE RiderEntity r SET r.online = false WHERE r.online = true AND (r.lastSeenAt IS NULL OR r.lastSeenAt < :cutoff)")
    int markStaleRidersOffline(@Param("cutoff") Instant cutoff);

    @Modifying(flushAutomatically = true)
    @Query("UPDATE RiderEntity r SET r.lastLat = :lat, r.lastLng = :lng, r.lastSeenAt = :seenAt, r.online = true WHERE r.id = :id")
    int updateLocation(@Param("id") String id,
                       @Param("lat") double lat,
                       @Param("lng") double lng,
                       @Param("seenAt") Instant seenAt);

    long countByOnlineTrueAndLastSeenAtGreaterThanEqual(Instant cutoff);
}

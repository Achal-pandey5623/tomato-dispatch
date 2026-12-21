package com.tomato.dispatch.dispatch;

import com.tomato.dispatch.actor.RiderEntity;
import com.tomato.dispatch.actor.RiderRepository;
import com.tomato.dispatch.auth.AuthPrincipal;
import com.tomato.dispatch.auth.Role;
import com.tomato.dispatch.common.AppException;
import com.tomato.dispatch.common.GeoUtils;
import com.tomato.dispatch.common.IdGenerator;
import com.tomato.dispatch.config.TomatoProperties;
import com.tomato.dispatch.location.RiderLocationService;
import com.tomato.dispatch.location.RiderLocationStore;
import com.tomato.dispatch.order.OrderDispatchTrigger;
import com.tomato.dispatch.order.OrderEntity;
import com.tomato.dispatch.order.OrderRepository;
import com.tomato.dispatch.order.OrderService;
import com.tomato.dispatch.order.OrderStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class DispatchService implements OrderDispatchTrigger {

    private static final Logger log = LoggerFactory.getLogger(DispatchService.class);
    private static final Set<OrderStatus> ACTIVE_RIDER_STATUSES = EnumSet.of(OrderStatus.READY, OrderStatus.PICKED_UP);

    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final DispatchOfferRepository offerRepository;
    private final DispatchQueueJobRepository queueJobRepository;
    private final DispatchQueue dispatchQueue;
    private final RiderLocationService locationService;
    private final OrderService orderService;
    private final TomatoProperties properties;
    private final Clock clock;

    public DispatchService(OrderRepository orderRepository,
                           RiderRepository riderRepository,
                           DispatchOfferRepository offerRepository,
                           DispatchQueueJobRepository queueJobRepository,
                           DispatchQueue dispatchQueue,
                           RiderLocationService locationService,
                           OrderService orderService,
                           TomatoProperties properties,
                           Clock clock) {
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.offerRepository = offerRepository;
        this.queueJobRepository = queueJobRepository;
        this.dispatchQueue = dispatchQueue;
        this.locationService = locationService;
        this.orderService = orderService;
        this.properties = properties;
        this.clock = clock;
    }

    @Override
    public void enqueueOrderForDispatch(String orderId, int attempt) {
        Instant now = clock.instant();
        String jobId = IdGenerator.prefixed("job");
        try {
            queueJobRepository.save(new DispatchQueueJobEntity(jobId, orderId, attempt, "QUEUED", now, now));
        } catch (Exception ex) {
            log.debug("Could not persist dispatch job row for {}: {}", orderId, ex.getMessage());
        }
        dispatchQueue.enqueue(new DispatchQueue.DispatchJob(jobId, orderId, attempt, now));
        log.debug("Enqueued dispatch job {} for order {} (attempt {})", jobId, orderId, attempt);
    }

    @Override
    @Transactional
    public void cancelPendingOffers(String orderId) {
        int cancelled = offerRepository.cancelPendingOffersForOrder(
                orderId, OfferStatus.PENDING, OfferStatus.SUPERSEDED, clock.instant());
        if (cancelled > 0) {
            log.debug("Superseded {} pending offer(s) for order {}", cancelled, orderId);
        }
    }

    private record ScoredCandidate(RiderEntity rider, double distanceKm, double score, boolean batchOrder) {}

    @Transactional
    public Optional<DispatchOfferEntity> processDispatchJob(DispatchQueue.DispatchJob job) {
        Instant now = clock.instant();

        // Lock order row so parallel dispatch workers never emit duplicate active offers
        OrderEntity order = orderRepository.findByIdForUpdate(job.orderId()).orElse(null);
        if (order == null || order.getStatus() != OrderStatus.READY || order.getAssignedRiderId() != null) {
            markJobStatus(job.jobId(), "SKIPPED");
            return Optional.empty();
        }

        if (offerRepository.existsByOrderIdAndStatusAndExpiresAtAfter(order.getId(), OfferStatus.PENDING, now)) {
            markJobStatus(job.jobId(), "SKIPPED");
            return Optional.empty();
        }

        List<DispatchOfferEntity> priorOffers = offerRepository.findByOrderIdOrderByOfferedAtAsc(order.getId());
        Set<String> excludedRiderIds = priorOffers.stream()
                .filter(o -> o.getStatus() == OfferStatus.EXPIRED
                        || o.getStatus() == OfferStatus.DECLINED
                        || o.getStatus() == OfferStatus.PENDING)
                .map(DispatchOfferEntity::getRiderId)
                .collect(Collectors.toCollection(HashSet::new));

        double surgeFactor = computeSurgeMultiplier();
        Optional<ScoredCandidate> candidateOpt = selectBestCandidate(order, excludedRiderIds, surgeFactor);

        // If every reachable rider already timed out/declined, allow a fresh retry cycle
        if (candidateOpt.isEmpty() && !excludedRiderIds.isEmpty()) {
            candidateOpt = selectBestCandidate(order, Set.of(), surgeFactor);
        }

        if (candidateOpt.isEmpty()) {
            scheduleRetry(order.getId(), job.attempt() + 1, now.plusSeconds(3));
            markJobStatus(job.jobId(), "NO_RIDER");
            log.info("No available rider for order {} (attempt {}); will retry in 3s", order.getId(), job.attempt());
            return Optional.empty();
        }

        ScoredCandidate chosen = candidateOpt.get();
        Instant expiresAt = now.plusSeconds(properties.getDispatch().getOfferTimeoutSeconds());
        DispatchOfferEntity offer = new DispatchOfferEntity(
                IdGenerator.prefixed("off"),
                order.getId(),
                chosen.rider().getId(),
                OfferStatus.PENDING,
                round2(chosen.distanceKm()),
                round2(chosen.score()),
                chosen.batchOrder(),
                now,
                expiresAt
        );
        offerRepository.save(offer);
        markJobStatus(job.jobId(), "OFFERED");

        orderService.recordSystemEvent(order.getId(), "OFFER_CREATED", order.getStatus().name(), Map.of(
                "offer_id", offer.getId(),
                "rider_id", chosen.rider().getId(),
                "distance_km", offer.getDistanceKm(),
                "batch_order", offer.isBatchOrder(),
                "surge_multiplier", round2(surgeFactor),
                "expires_at", expiresAt.toString()
        ));

        log.info("Offered order {} to rider {} (dist={}km, batch={}, expires={})",
                order.getId(), chosen.rider().getId(), offer.getDistanceKm(), offer.isBatchOrder(), expiresAt);
        return Optional.of(offer);
    }

    private Optional<ScoredCandidate> selectBestCandidate(OrderEntity order,
                                                          Set<String> excludedRiderIds,
                                                          double surgeMultiplier) {
        List<Double> radii = properties.getDispatch().getSearchRadiiKm();
        double batchMaxDetour = properties.getDispatch().getBatchMaxDetourKm();

        for (double radiusKm : radii) {
            List<RiderLocationStore.NearbyRider> nearby =
                    locationService.findNearbyOnline(order.getPickupLat(), order.getPickupLng(), radiusKm);
            if (nearby.isEmpty()) {
                continue;
            }

            List<String> ids = nearby.stream().map(RiderLocationStore.NearbyRider::riderId).toList();
            Map<String, RiderEntity> ridersById = riderRepository.findAllById(ids).stream()
                    .collect(Collectors.toMap(RiderEntity::getId, r -> r));

            Instant cutoff = clock.instant().minusSeconds(properties.getRider().getOfflineAfterSeconds());
            List<ScoredCandidate> scored = new java.util.ArrayList<>();

            for (RiderLocationStore.NearbyRider nr : nearby) {
                if (excludedRiderIds.contains(nr.riderId())) {
                    continue;
                }
                RiderEntity rider = ridersById.get(nr.riderId());
                if (rider == null || !rider.isOnline() || rider.getLastSeenAt() == null || rider.getLastSeenAt().isBefore(cutoff)) {
                    continue;
                }
                if (rider.getActiveLoad() >= rider.getCapacity()) {
                    continue;
                }

                boolean isBatch = false;
                double score = nr.distanceKm();

                if (rider.getActiveLoad() > 0) {
                    // Bonus: Route-aware batching when rider has spare capacity
                    double detourKm = estimateBatchDetourKm(rider.getId(), order);
                    if (detourKm > batchMaxDetour && surgeMultiplier < 1.5) {
                        continue;
                    }
                    isBatch = true;
                    score = nr.distanceKm() + (detourKm * 0.8) + 0.5;
                }

                // Prefer riders with fewer active pending offers so parallel READY orders fan out cleanly
                long pendingOffersForRider = offerRepository
                        .findByRiderIdAndStatusAndExpiresAtAfterOrderByOfferedAtAsc(rider.getId(), OfferStatus.PENDING, clock.instant())
                        .size();
                score += pendingOffersForRider * 0.75;

                scored.add(new ScoredCandidate(rider, nr.distanceKm(), score, isBatch));
            }

            if (!scored.isEmpty()) {
                scored.sort(Comparator.comparingDouble(ScoredCandidate::score)
                        .thenComparingDouble(ScoredCandidate::distanceKm));
                return Optional.of(scored.get(0));
            }
        }
        return Optional.empty();
    }

    private double estimateBatchDetourKm(String riderId, OrderEntity newOrder) {
        List<OrderEntity> activeOrders = orderRepository.findByAssignedRiderIdAndStatusIn(riderId, ACTIVE_RIDER_STATUSES);
        if (activeOrders.isEmpty()) {
            return 0.0;
        }
        double minDetour = Double.MAX_VALUE;
        for (OrderEntity existing : activeOrders) {
            double pickupGap = GeoUtils.haversineKm(
                    existing.getPickupLat(), existing.getPickupLng(),
                    newOrder.getPickupLat(), newOrder.getPickupLng());
            double dropoffGap = GeoUtils.haversineKm(
                    existing.getDropoffLat(), existing.getDropoffLng(),
                    newOrder.getDropoffLat(), newOrder.getDropoffLng());
            minDetour = Math.min(minDetour, (pickupGap + dropoffGap) / 2.0);
        }
        return minDetour;
    }

    public double computeSurgeMultiplier() {
        long unassignedReady = orderRepository.countByStatusAndAssignedRiderIdIsNull(OrderStatus.READY);
        Instant cutoff = clock.instant().minusSeconds(properties.getRider().getOfflineAfterSeconds());
        long onlineRiders = riderRepository.countByOnlineTrueAndLastSeenAtGreaterThanEqual(cutoff);
        if (onlineRiders == 0) {
            return unassignedReady > 0 ? 2.0 : 1.0;
        }
        double ratio = (double) unassignedReady / onlineRiders;
        if (ratio <= 0.5) return 1.0;
        return Math.min(2.5, 1.0 + (ratio - 0.5) * 0.5);
    }

    public List<Map<String, Object>> getActiveOffersForRider(String riderId) {
        Instant now = clock.instant();
        return offerRepository
                .findByRiderIdAndStatusAndExpiresAtAfterOrderByOfferedAtAsc(riderId, OfferStatus.PENDING, now)
                .stream()
                .map(o -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("offer_id", o.getId());
                    m.put("order_id", o.getOrderId());
                    m.put("status", o.getStatus().name());
                    m.put("distance_km", o.getDistanceKm());
                    m.put("batch_order", o.isBatchOrder());
                    m.put("expires_at", o.getExpiresAt());
                    return m;
                })
                .toList();
    }

    @Transactional
    public Map<String, Object> acceptOffer(String riderId, String offerId, AuthPrincipal principal) {
        if (!principal.isAdmin() && !(principal.role() == Role.RIDER && principal.actorId().equals(riderId))) {
            throw AppException.forbidden("FORBIDDEN", "Only this rider or an admin can accept this offer");
        }

        DispatchOfferEntity offerSnapshot = offerRepository.findById(offerId)
                .orElseThrow(() -> AppException.notFound("OFFER_NOT_FOUND", "Offer not found: " + offerId));

        if (!offerSnapshot.getRiderId().equals(riderId)) {
            throw AppException.forbidden("OFFER_WRONG_RIDER", "Offer does not belong to rider " + riderId);
        }

        String orderId = offerSnapshot.getOrderId();

        // Strict lock order: Order -> Rider (prevents deadlocks under parallel accepts)
        OrderEntity order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> AppException.notFound("ORDER_NOT_FOUND", "Order not found: " + orderId));
        RiderEntity rider = riderRepository.findByIdForUpdate(riderId)
                .orElseThrow(() -> AppException.notFound("RIDER_NOT_FOUND", "Rider not found: " + riderId));

        Instant now = clock.instant();

        if (order.getAssignedRiderId() != null) {
            throw AppException.conflict("ORDER_ALREADY_ASSIGNED", "Order is already assigned to another rider");
        }
        if (order.getStatus() != OrderStatus.READY) {
            throw AppException.conflict("ORDER_NOT_READY", "Order is not in READY state (current: " + order.getStatus() + ")");
        }
        if (rider.getActiveLoad() >= rider.getCapacity()) {
            throw AppException.conflict("RIDER_AT_CAPACITY", "Rider has reached maximum carrying capacity (" + rider.getCapacity() + ")");
        }

        // Atomic conditional updates (belt-and-suspenders alongside pessimistic locks + UNIQUE guard)
        int orderClaimed = orderRepository.tryAssignRider(orderId, riderId, OrderStatus.READY);
        if (orderClaimed != 1) {
            throw AppException.conflict("ORDER_ALREADY_ASSIGNED", "Order could not be claimed; already assigned or status changed");
        }

        int riderClaimed = riderRepository.tryIncrementLoad(riderId);
        if (riderClaimed != 1) {
            throw AppException.conflict("RIDER_AT_CAPACITY", "Rider capacity exceeded");
        }

        int offerClaimed;
        try {
            offerClaimed = offerRepository.tryAcceptOffer(
                    offerId, orderId, riderId, OfferStatus.PENDING, OfferStatus.ACCEPTED, now);
        } catch (DataIntegrityViolationException ex) {
            throw AppException.conflict("ORDER_ALREADY_ASSIGNED", "Order already has an accepted offer");
        }
        if (offerClaimed != 1) {
            throw AppException.conflict("OFFER_NOT_AVAILABLE", "Offer has expired, been declined, or was already processed");
        }

        offerRepository.supersedeOtherPendingOffers(orderId, offerId, OfferStatus.PENDING, OfferStatus.SUPERSEDED, now);

        orderService.recordSystemEvent(orderId, "RIDER_ASSIGNED", OrderStatus.READY.name(), Map.of(
                "offer_id", offerId,
                "rider_id", riderId,
                "batch_order", offerSnapshot.isBatchOrder()
        ));

        int newLoad = rider.getActiveLoad() + 1;
        int capacity = rider.getCapacity();

        runAfterCommit(() -> orderService.notifyOrderUpdated(orderId, "status"));

        log.info("Rider {} ACCEPTED offer {} for order {} (load {}/{})", riderId, offerId, orderId, newLoad, capacity);

        return Map.of(
                "offer_id", offerId,
                "order_id", orderId,
                "rider_id", riderId,
                "status", "ACCEPTED",
                "active_load", newLoad,
                "capacity", capacity,
                "accepted_at", now
        );
    }

    @Transactional
    public Map<String, Object> declineOffer(String riderId, String offerId, AuthPrincipal principal) {
        if (!principal.isAdmin() && !(principal.role() == Role.RIDER && principal.actorId().equals(riderId))) {
            throw AppException.forbidden("FORBIDDEN", "Only this rider or an admin can decline this offer");
        }
        DispatchOfferEntity offer = offerRepository.findById(offerId)
                .orElseThrow(() -> AppException.notFound("OFFER_NOT_FOUND", "Offer not found: " + offerId));
        if (!offer.getRiderId().equals(riderId)) {
            throw AppException.forbidden("OFFER_WRONG_RIDER", "Offer does not belong to rider " + riderId);
        }

        Instant now = clock.instant();
        int updated = offerRepository.transitionOfferStatus(offerId, OfferStatus.PENDING, OfferStatus.DECLINED, now);
        if (updated != 1) {
            throw AppException.conflict("OFFER_NOT_AVAILABLE", "Offer is no longer pending");
        }

        orderService.recordSystemEvent(offer.getOrderId(), "OFFER_DECLINED", OrderStatus.READY.name(), Map.of(
                "offer_id", offerId,
                "rider_id", riderId
        ));

        String orderId = offer.getOrderId();
        runAfterCommit(() -> enqueueOrderForDispatch(orderId, 1));

        return Map.of("offer_id", offerId, "order_id", orderId, "status", "DECLINED");
    }

    @Scheduled(fixedDelayString = "${tomato.dispatch.expiry-sweep-ms:1000}")
    @Transactional
    public int expireTimedOutOffers() {
        Instant now = clock.instant();
        List<DispatchOfferEntity> expiredOffers =
                offerRepository.findByStatusAndExpiresAtLessThanEqual(OfferStatus.PENDING, now);

        int count = 0;
        for (DispatchOfferEntity offer : expiredOffers) {
            int updated = offerRepository.transitionOfferStatus(
                    offer.getId(), OfferStatus.PENDING, OfferStatus.EXPIRED, now);
            if (updated == 1) {
                count++;
                String orderId = offer.getOrderId();
                orderService.recordSystemEvent(orderId, "OFFER_EXPIRED", OrderStatus.READY.name(), Map.of(
                        "offer_id", offer.getId(),
                        "rider_id", offer.getRiderId()
                ));
                log.info("Expired offer {} for order {} (rider {}); re-enqueueing dispatch",
                        offer.getId(), orderId, offer.getRiderId());
                runAfterCommit(() -> enqueueOrderForDispatch(orderId, 1));
            }
        }

        // Also re-enqueue any delayed retries whose availableAt has passed
        List<DispatchQueueJobEntity> waitingJobs = queueJobRepository.findByStatusOrderByCreatedAtAsc("WAITING_RETRY");
        for (DispatchQueueJobEntity retryJob : waitingJobs) {
            if (!retryJob.getAvailableAt().isAfter(now)) {
                retryJob.setStatus("QUEUED");
                queueJobRepository.save(retryJob);
                String orderId = retryJob.getOrderId();
                int attempt = retryJob.getAttempt();
                String jobId = retryJob.getId();
                runAfterCommit(() -> dispatchQueue.enqueue(new DispatchQueue.DispatchJob(jobId, orderId, attempt, now)));
            }
        }

        return count;
    }

    private void scheduleRetry(String orderId, int attempt, Instant availableAt) {
        if (attempt > 20) {
            return;
        }
        String jobId = IdGenerator.prefixed("job");
        queueJobRepository.save(new DispatchQueueJobEntity(jobId, orderId, attempt, "WAITING_RETRY", availableAt, clock.instant()));
    }

    private void markJobStatus(String jobId, String status) {
        if (jobId == null) return;
        queueJobRepository.findById(jobId).ifPresent(j -> {
            j.setStatus(status);
            queueJobRepository.save(j);
        });
    }

    private void runAfterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}

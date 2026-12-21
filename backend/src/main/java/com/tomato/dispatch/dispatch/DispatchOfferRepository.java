package com.tomato.dispatch.dispatch;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface DispatchOfferRepository extends JpaRepository<DispatchOfferEntity, String> {

    List<DispatchOfferEntity> findByRiderIdAndStatusAndExpiresAtAfterOrderByOfferedAtAsc(
            String riderId, OfferStatus status, Instant now);

    List<DispatchOfferEntity> findByOrderIdOrderByOfferedAtAsc(String orderId);

    List<DispatchOfferEntity> findByOrderIdAndStatus(String orderId, OfferStatus status);

    List<DispatchOfferEntity> findByStatusAndExpiresAtLessThanEqual(OfferStatus status, Instant now);

    List<DispatchOfferEntity> findByStatusOrderByOfferedAtDesc(OfferStatus status);

    boolean existsByOrderIdAndStatusAndExpiresAtAfter(String orderId, OfferStatus status, Instant now);

    long countByStatus(OfferStatus status);

    long countByOrderIdAndStatus(String orderId, OfferStatus status);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE DispatchOfferEntity o SET o.status = :newStatus, o.respondedAt = :now, o.acceptedOrderGuard = :orderId " +
            "WHERE o.id = :offerId AND o.orderId = :orderId AND o.riderId = :riderId AND o.status = :expectedStatus AND o.expiresAt > :now")
    int tryAcceptOffer(@Param("offerId") String offerId,
                       @Param("orderId") String orderId,
                       @Param("riderId") String riderId,
                       @Param("expectedStatus") OfferStatus expectedStatus,
                       @Param("newStatus") OfferStatus newStatus,
                       @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE DispatchOfferEntity o SET o.status = :newStatus, o.respondedAt = :now " +
            "WHERE o.id = :offerId AND o.status = :expectedStatus")
    int transitionOfferStatus(@Param("offerId") String offerId,
                              @Param("expectedStatus") OfferStatus expectedStatus,
                              @Param("newStatus") OfferStatus newStatus,
                              @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE DispatchOfferEntity o SET o.status = :newStatus, o.respondedAt = :now " +
            "WHERE o.orderId = :orderId AND o.status = :expectedStatus AND o.id <> :exceptOfferId")
    int supersedeOtherPendingOffers(@Param("orderId") String orderId,
                                    @Param("exceptOfferId") String exceptOfferId,
                                    @Param("expectedStatus") OfferStatus expectedStatus,
                                    @Param("newStatus") OfferStatus newStatus,
                                    @Param("now") Instant now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("UPDATE DispatchOfferEntity o SET o.status = :newStatus, o.respondedAt = :now " +
            "WHERE o.orderId = :orderId AND o.status = :expectedStatus")
    int cancelPendingOffersForOrder(@Param("orderId") String orderId,
                                    @Param("expectedStatus") OfferStatus expectedStatus,
                                    @Param("newStatus") OfferStatus newStatus,
                                    @Param("now") Instant now);
}

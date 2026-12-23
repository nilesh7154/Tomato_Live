package com.tomatolive.dispatch.repository;

import com.tomatolive.dispatch.DispatchOffer;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface DispatchOfferRepository extends JpaRepository<DispatchOffer, UUID> {

    record OfferHeader(UUID id, UUID orderId, UUID riderId) {
    }

    @Query("""
            SELECT new com.tomatolive.dispatch.repository.DispatchOfferRepository$OfferHeader(d.id, d.orderId, d.riderId)
              FROM DispatchOffer d
             WHERE d.id = :id
            """)
    Optional<OfferHeader> findHeaderById(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT d FROM DispatchOffer d WHERE d.id = :id")
    Optional<DispatchOffer> findByIdForUpdate(@Param("id") UUID id);

    @Query("""
            SELECT d FROM DispatchOffer d
             WHERE d.orderId = :orderId
               AND d.status = com.tomatolive.dispatch.OfferStatus.PENDING
            """)
    Optional<DispatchOffer> findPendingOfferByOrderId(@Param("orderId") UUID orderId);

    @Query("""
            SELECT d FROM DispatchOffer d
             WHERE d.riderId = :riderId
               AND d.status = com.tomatolive.dispatch.OfferStatus.PENDING
               AND d.expiresAt > :now
             ORDER BY d.createdAt ASC
            """)
    List<DispatchOffer> findActivePendingOffersForRider(
            @Param("riderId") UUID riderId,
            @Param("now") Instant now
    );

    @Query("""
            SELECT d.riderId FROM DispatchOffer d
             WHERE d.orderId = :orderId
            """)
    List<UUID> findPreviouslyOfferedRiderIds(@Param("orderId") UUID orderId);

    @Query("""
            SELECT d.id FROM DispatchOffer d
             WHERE d.status = com.tomatolive.dispatch.OfferStatus.PENDING
               AND d.expiresAt <= :now
             ORDER BY d.expiresAt ASC
            """)
    List<UUID> findExpiredPendingOfferIds(@Param("now") Instant now);

    List<DispatchOffer> findByOrderIdOrderByCreatedAtAsc(UUID orderId);
}

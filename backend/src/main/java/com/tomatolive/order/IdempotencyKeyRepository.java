package com.tomatolive.order;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, UUID> {

    @Modifying
    @Query(value = """
            INSERT INTO idempotency_keys (id, customer_id, idempotency_key, request_hash, order_id, response_status, created_at)
            VALUES (:id, :customerId, :idempotencyKey, :requestHash, NULL, :responseStatus, :createdAt)
            ON CONFLICT (customer_id, idempotency_key) DO NOTHING
            """, nativeQuery = true)
    int tryClaimKey(
            @Param("id") UUID id,
            @Param("customerId") UUID customerId,
            @Param("idempotencyKey") String idempotencyKey,
            @Param("requestHash") String requestHash,
            @Param("responseStatus") int responseStatus,
            @Param("createdAt") Instant createdAt
    );

    @Modifying
    @Query(value = """
            UPDATE idempotency_keys
               SET order_id = :orderId,
                   response_status = :responseStatus
             WHERE id = :id
            """, nativeQuery = true)
    void attachOrder(
            @Param("id") UUID id,
            @Param("orderId") UUID orderId,
            @Param("responseStatus") int responseStatus
    );

    Optional<IdempotencyKey> findByCustomerIdAndIdempotencyKey(UUID customerId, String idempotencyKey);
}

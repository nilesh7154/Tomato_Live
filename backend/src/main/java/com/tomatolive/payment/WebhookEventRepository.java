package com.tomatolive.payment;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface WebhookEventRepository extends JpaRepository<WebhookEvent, UUID> {

    @Modifying
    @Query(value = """
            INSERT INTO webhook_events
                (id, event_id, event_type, order_id, amount, payload_hash, processing_status, received_at, processed_at)
            VALUES
                (:id, :eventId, :eventType, :orderId, :amount, :payloadHash, :processingStatus, :receivedAt, :processedAt)
            ON CONFLICT (event_id) DO NOTHING
            """, nativeQuery = true)
    int tryClaimEvent(
            @Param("id") UUID id,
            @Param("eventId") String eventId,
            @Param("eventType") String eventType,
            @Param("orderId") UUID orderId,
            @Param("amount") BigDecimal amount,
            @Param("payloadHash") String payloadHash,
            @Param("processingStatus") String processingStatus,
            @Param("receivedAt") Instant receivedAt,
            @Param("processedAt") Instant processedAt
    );

    Optional<WebhookEvent> findByEventId(String eventId);
}

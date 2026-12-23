package com.tomatolive.outbox;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.config.DispatchProperties;
import com.tomatolive.config.RabbitMqConfig;
import com.tomatolive.dispatch.DispatchMessage;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Service
public class OutboxPublisher {

    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    public record ClaimedOutboxRow(UUID id, String eventType, String payload, int retryCount) {
    }

    private final NamedParameterJdbcTemplate jdbcTemplate;
    private final RabbitTemplate rabbitTemplate;
    private final DispatchProperties dispatchProperties;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final MeterRegistry meterRegistry;

    public OutboxPublisher(
            NamedParameterJdbcTemplate jdbcTemplate,
            RabbitTemplate rabbitTemplate,
            DispatchProperties dispatchProperties,
            ObjectMapper objectMapper,
            Clock clock,
            MeterRegistry meterRegistry
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.rabbitTemplate = rabbitTemplate;
        this.dispatchProperties = dispatchProperties;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.meterRegistry = meterRegistry;
    }

    @Async("dispatchTaskExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOutboxCommitted(OutboxCommittedEvent event) {
        ClaimedOutboxRow claimed = claimSingleEvent(event.outboxEventId());
        if (claimed != null) {
            publishClaimedEvent(claimed);
        }
    }

    public int publishPendingBatch() {
        List<ClaimedOutboxRow> batch = claimBatch(dispatchProperties.outboxBatchSize());
        int published = 0;
        for (ClaimedOutboxRow row : batch) {
            if (publishClaimedEvent(row)) {
                published++;
            }
        }
        return published;
    }

    @Transactional
    public List<ClaimedOutboxRow> claimBatch(int batchSize) {
        Instant now = clock.instant();
        Instant leaseUntil = now.plusSeconds(dispatchProperties.outboxLeaseSeconds());
        String sql = """
                WITH cte AS (
                    SELECT id
                      FROM outbox_events
                     WHERE status = 'PENDING'
                       AND next_attempt_at <= :now
                     ORDER BY created_at ASC
                     FOR UPDATE SKIP LOCKED
                     LIMIT :batchSize
                )
                UPDATE outbox_events o
                   SET next_attempt_at = :leaseUntil
                  FROM cte
                 WHERE o.id = cte.id
                RETURNING o.id, o.event_type, o.payload, o.retry_count
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("now", Timestamp.from(now))
                .addValue("leaseUntil", Timestamp.from(leaseUntil))
                .addValue("batchSize", batchSize);

        return jdbcTemplate.query(sql, params, (rs, rowNum) -> new ClaimedOutboxRow(
                rs.getObject("id", UUID.class),
                rs.getString("event_type"),
                rs.getString("payload"),
                rs.getInt("retry_count")
        ));
    }

    @Transactional
    public ClaimedOutboxRow claimSingleEvent(UUID eventId) {
        Instant now = clock.instant();
        Instant leaseUntil = now.plusSeconds(dispatchProperties.outboxLeaseSeconds());
        String sql = """
                UPDATE outbox_events
                   SET next_attempt_at = :leaseUntil
                 WHERE id = :id
                   AND status = 'PENDING'
                   AND next_attempt_at <= :now
                RETURNING id, event_type, payload, retry_count
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("id", eventId)
                .addValue("now", Timestamp.from(now))
                .addValue("leaseUntil", Timestamp.from(leaseUntil));

        List<ClaimedOutboxRow> rows = jdbcTemplate.query(sql, params, (rs, rowNum) -> new ClaimedOutboxRow(
                rs.getObject("id", UUID.class),
                rs.getString("event_type"),
                rs.getString("payload"),
                rs.getInt("retry_count")
        ));
        return rows.isEmpty() ? null : rows.get(0);
    }

    public boolean publishClaimedEvent(ClaimedOutboxRow row) {
        try {
            DispatchMessage message = toDispatchMessage(row);
            CorrelationData correlation = new CorrelationData(row.id().toString());
            rabbitTemplate.convertAndSend(
                    RabbitMqConfig.DISPATCH_EXCHANGE,
                    RabbitMqConfig.ROUTING_KEY_DISPATCH,
                    message,
                    correlation
            );

            CorrelationData.Confirm confirm = correlation.getFuture()
                    .get(dispatchProperties.outboxConfirmTimeoutMs(), TimeUnit.MILLISECONDS);
            if (!confirm.isAck() || correlation.getReturned() != null) {
                String reason = confirm.getReason() != null ? confirm.getReason() : "Broker NACK or unroutable return";
                throw new IllegalStateException("RabbitMQ publisher confirm failed: " + reason);
            }

            markPublished(row.id());
            meterRegistry.counter("tomatolive.dispatch.outbox.published").increment();
            return true;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            recordFailure(row, ex);
            return false;
        }
    }

    @Transactional
    public void markPublished(UUID id) {
        jdbcTemplate.update(
                """
                UPDATE outbox_events
                   SET status = 'PUBLISHED',
                       published_at = :now,
                       last_error = NULL
                 WHERE id = :id
                   AND status = 'PENDING'
                """,
                new MapSqlParameterSource()
                        .addValue("id", id)
                        .addValue("now", Timestamp.from(clock.instant()))
        );
    }

    @Transactional
    public void recordFailure(ClaimedOutboxRow row, Exception ex) {
        int nextRetry = row.retryCount() + 1;
        Instant now = clock.instant();
        String err = ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName();
        if (err.length() > 1000) {
            err = err.substring(0, 1000);
        }

        if (nextRetry >= dispatchProperties.outboxMaxRetries()) {
            jdbcTemplate.update(
                    """
                    UPDATE outbox_events
                       SET status = 'FAILED',
                           retry_count = :retryCount,
                           last_error = :lastError
                     WHERE id = :id
                    """,
                    new MapSqlParameterSource()
                            .addValue("id", row.id())
                            .addValue("retryCount", nextRetry)
                            .addValue("lastError", err)
            );
            meterRegistry.counter("tomatolive.dispatch.outbox.failed").increment();
            log.error("Outbox event={} permanently failed after {} retries: {}", row.id(), nextRetry, err);
            return;
        }

        long backoffSeconds = Math.min(60L, 1L << Math.min(nextRetry, 6));
        Instant nextAttempt = now.plusSeconds(backoffSeconds);
        jdbcTemplate.update(
                """
                UPDATE outbox_events
                   SET status = 'PENDING',
                       retry_count = :retryCount,
                       next_attempt_at = :nextAttemptAt,
                       last_error = :lastError
                 WHERE id = :id
                """,
                new MapSqlParameterSource()
                        .addValue("id", row.id())
                        .addValue("retryCount", nextRetry)
                        .addValue("nextAttemptAt", Timestamp.from(nextAttempt))
                        .addValue("lastError", err)
        );
        meterRegistry.counter("tomatolive.dispatch.outbox.retried").increment();
        log.warn("Outbox event={} publish failed (attempt {}), retrying at {}: {}", row.id(), nextRetry, nextAttempt, err);
    }

    private DispatchMessage toDispatchMessage(ClaimedOutboxRow row) throws Exception {
        JsonNode root = objectMapper.readTree(row.payload());
        return new DispatchMessage(
                UUID.fromString(root.get("event_id").asText()),
                UUID.fromString(root.get("order_id").asText()),
                UUID.fromString(root.get("restaurant_id").asText()),
                root.get("restaurant_lat").asDouble(),
                root.get("restaurant_lng").asDouble(),
                root.get("delivery_lat").asDouble(),
                root.get("delivery_lng").asDouble(),
                Instant.parse(root.get("ready_at").asText()),
                1
        );
    }
}

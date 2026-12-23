package com.tomatolive.dispatch.service;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Releases rider active or reserved capacity exactly once using conditional PostgreSQL updates.
 */
@Service
public class RiderCapacityReleaseService {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public RiderCapacityReleaseService(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void releaseOnDelivery(UUID orderId, Instant now) {
        releaseActiveAssignment(orderId, "COMPLETED", now);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void releaseOnCancellation(UUID orderId, Instant now) {
        releaseActiveAssignment(orderId, "CANCELLED", now);
        cancelPendingOfferAndReleaseReservation(orderId, now);
    }

    private void releaseActiveAssignment(UUID orderId, String newAssignmentStatus, Instant now) {
        String sql = """
                UPDATE rider_assignments
                   SET status = :newStatus,
                       capacity_released = TRUE,
                       completed_at = CASE WHEN :newStatus = 'COMPLETED' THEN :now ELSE completed_at END,
                       released_at = :now
                 WHERE order_id = :orderId
                   AND capacity_released = FALSE
                RETURNING rider_id
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("newStatus", newAssignmentStatus)
                .addValue("orderId", orderId)
                .addValue("now", Timestamp.from(now));

        List<UUID> riderIds = jdbcTemplate.query(sql, params, (rs, rowNum) -> rs.getObject("rider_id", UUID.class));
        for (UUID riderId : riderIds) {
            jdbcTemplate.update(
                    "UPDATE riders SET active_count = active_count - 1, updated_at = :now WHERE id = :riderId AND active_count > 0",
                    new MapSqlParameterSource()
                            .addValue("riderId", riderId)
                            .addValue("now", Timestamp.from(now))
            );
        }
    }

    private void cancelPendingOfferAndReleaseReservation(UUID orderId, Instant now) {
        String sql = """
                UPDATE dispatch_offers
                   SET status = 'CANCELLED',
                       capacity_released = TRUE,
                       responded_at = :now,
                       updated_at = :now
                 WHERE order_id = :orderId
                   AND status = 'PENDING'
                   AND capacity_released = FALSE
                RETURNING rider_id
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("orderId", orderId)
                .addValue("now", Timestamp.from(now));

        List<UUID> riderIds = jdbcTemplate.query(sql, params, (rs, rowNum) -> rs.getObject("rider_id", UUID.class));
        for (UUID riderId : riderIds) {
            jdbcTemplate.update(
                    "UPDATE riders SET reserved_count = reserved_count - 1, updated_at = :now WHERE id = :riderId AND reserved_count > 0",
                    new MapSqlParameterSource()
                            .addValue("riderId", riderId)
                            .addValue("now", Timestamp.from(now))
            );
        }
    }
}

package com.tomatolive.rider;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

public interface RiderRepository extends JpaRepository<Rider, UUID> {

    Optional<Rider> findByUserId(UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM Rider r WHERE r.id = :id")
    Optional<Rider> findByIdForUpdate(@Param("id") UUID id);

    @Modifying
    @Query(value = """
            UPDATE riders
               SET reserved_count = reserved_count + 1,
                   updated_at = :now
             WHERE id = :riderId
               AND is_available = TRUE
               AND (active_count + reserved_count) < capacity
            """, nativeQuery = true)
    int tryReserveCapacity(@Param("riderId") UUID riderId, @Param("now") Instant now);

    @Modifying
    @Query(value = """
            UPDATE riders
               SET reserved_count = reserved_count - 1,
                   updated_at = :now
             WHERE id = :riderId
               AND reserved_count > 0
            """, nativeQuery = true)
    int releaseReservedCapacity(@Param("riderId") UUID riderId, @Param("now") Instant now);

    @Modifying
    @Query(value = """
            UPDATE riders
               SET reserved_count = reserved_count - 1,
                   active_count = active_count + 1,
                   updated_at = :now
             WHERE id = :riderId
               AND reserved_count > 0
               AND (active_count + 1) <= capacity
            """, nativeQuery = true)
    int confirmReservedToActive(@Param("riderId") UUID riderId, @Param("now") Instant now);
}

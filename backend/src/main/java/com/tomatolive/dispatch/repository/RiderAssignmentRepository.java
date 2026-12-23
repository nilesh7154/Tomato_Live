package com.tomatolive.dispatch.repository;

import com.tomatolive.dispatch.RiderAssignment;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface RiderAssignmentRepository extends JpaRepository<RiderAssignment, UUID> {

    Optional<RiderAssignment> findByOrderId(UUID orderId);

    boolean existsByOrderId(UUID orderId);
}

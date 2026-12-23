package com.tomatolive.dispatch;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "rider_assignments")
public class RiderAssignment {

    @Id
    private UUID id;

    @Column(name = "order_id", nullable = false, unique = true)
    private UUID orderId;

    @Column(name = "rider_id", nullable = false)
    private UUID riderId;

    @Column(name = "offer_id", nullable = false, unique = true)
    private UUID offerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private RiderAssignmentStatus status;

    @Column(name = "capacity_released", nullable = false)
    private boolean capacityReleased;

    @Column(name = "assigned_at", nullable = false)
    private Instant assignedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "released_at")
    private Instant releasedAt;

    protected RiderAssignment() {
    }

    public RiderAssignment(UUID id, UUID orderId, UUID riderId, UUID offerId, Instant assignedAt) {
        this.id = id;
        this.orderId = orderId;
        this.riderId = riderId;
        this.offerId = offerId;
        this.status = RiderAssignmentStatus.ACTIVE;
        this.capacityReleased = false;
        this.assignedAt = assignedAt;
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public UUID getRiderId() {
        return riderId;
    }

    public UUID getOfferId() {
        return offerId;
    }

    public RiderAssignmentStatus getStatus() {
        return status;
    }

    public boolean isCapacityReleased() {
        return capacityReleased;
    }

    public Instant getAssignedAt() {
        return assignedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public Instant getReleasedAt() {
        return releasedAt;
    }
}

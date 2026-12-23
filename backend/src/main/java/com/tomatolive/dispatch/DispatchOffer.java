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
@Table(name = "dispatch_offers")
public class DispatchOffer {

    @Id
    private UUID id;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Column(name = "rider_id", nullable = false)
    private UUID riderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private OfferStatus status;

    @Column(name = "attempt_number", nullable = false)
    private int attemptNumber;

    @Column(name = "distance_meters")
    private Double distanceMeters;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "responded_at")
    private Instant respondedAt;

    @Column(name = "capacity_released", nullable = false)
    private boolean capacityReleased;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected DispatchOffer() {
    }

    public DispatchOffer(
            UUID id,
            UUID orderId,
            UUID riderId,
            int attemptNumber,
            Double distanceMeters,
            Instant expiresAt,
            Instant now
    ) {
        this.id = id;
        this.orderId = orderId;
        this.riderId = riderId;
        this.status = OfferStatus.PENDING;
        this.attemptNumber = attemptNumber;
        this.distanceMeters = distanceMeters;
        this.expiresAt = expiresAt;
        this.capacityReleased = false;
        this.createdAt = now;
        this.updatedAt = now;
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

    public OfferStatus getStatus() {
        return status;
    }

    public int getAttemptNumber() {
        return attemptNumber;
    }

    public Double getDistanceMeters() {
        return distanceMeters;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getRespondedAt() {
        return respondedAt;
    }

    public boolean isCapacityReleased() {
        return capacityReleased;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void markAccepted(Instant now) {
        this.status = OfferStatus.ACCEPTED;
        this.respondedAt = now;
        this.capacityReleased = true;
        this.updatedAt = now;
    }

    public void markExpired(Instant now) {
        this.status = OfferStatus.EXPIRED;
        this.capacityReleased = true;
        this.updatedAt = now;
    }
}

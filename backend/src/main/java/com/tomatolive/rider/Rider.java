package com.tomatolive.rider;

import com.tomatolive.auth.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "riders")
public class Rider {

    @Id
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;

    @Column(name = "capacity", nullable = false)
    private int capacity;

    @Column(name = "active_count", nullable = false)
    private int activeCount;

    @Column(name = "reserved_count", nullable = false)
    private int reservedCount;

    @Column(name = "is_available", nullable = false)
    private boolean available = true;

    @Column(name = "last_known_lat")
    private Double lastKnownLat;

    @Column(name = "last_known_lng")
    private Double lastKnownLng;

    @Column(name = "last_seen_at")
    private Instant lastSeenAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Rider() {
    }

    public Rider(
            UUID id,
            User user,
            int capacity,
            Double lastKnownLat,
            Double lastKnownLng,
            Instant lastSeenAt,
            Instant now
    ) {
        this.id = id;
        this.user = user;
        this.capacity = capacity;
        this.activeCount = 0;
        this.reservedCount = 0;
        this.available = true;
        this.lastKnownLat = lastKnownLat;
        this.lastKnownLng = lastKnownLng;
        this.lastSeenAt = lastSeenAt;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public int getCapacity() {
        return capacity;
    }

    public int getActiveCount() {
        return activeCount;
    }

    public int getReservedCount() {
        return reservedCount;
    }

    public boolean isAvailable() {
        return available;
    }

    public Double getLastKnownLat() {
        return lastKnownLat;
    }

    public Double getLastKnownLng() {
        return lastKnownLng;
    }

    public Instant getLastSeenAt() {
        return lastSeenAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public int availableSlots() {
        return capacity - (activeCount + reservedCount);
    }
}

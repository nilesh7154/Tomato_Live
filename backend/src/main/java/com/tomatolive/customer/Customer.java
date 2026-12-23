package com.tomatolive.customer;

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
@Table(name = "customers")
public class Customer {

    @Id
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "user_id", nullable = false, unique = true)
    private User user;

    @Column(name = "phone", length = 32)
    private String phone;

    @Column(name = "default_lat")
    private Double defaultLat;

    @Column(name = "default_lng")
    private Double defaultLng;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    protected Customer() {
    }

    public Customer(UUID id, User user, String phone, Double defaultLat, Double defaultLng, Instant createdAt) {
        this.id = id;
        this.user = user;
        this.phone = phone;
        this.defaultLat = defaultLat;
        this.defaultLng = defaultLng;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public User getUser() {
        return user;
    }

    public String getPhone() {
        return phone;
    }

    public Double getDefaultLat() {
        return defaultLat;
    }

    public Double getDefaultLng() {
        return defaultLng;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}

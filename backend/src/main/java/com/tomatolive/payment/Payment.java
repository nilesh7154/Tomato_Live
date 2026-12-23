package com.tomatolive.payment;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "payments")
public class Payment {

    @Id
    private UUID id;

    @Column(name = "order_id", nullable = false, unique = true)
    private UUID orderId;

    @Column(name = "status", nullable = false, length = 32)
    private String status;

    @Column(name = "amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal amount;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "provider_event_id", length = 128)
    private String providerEventId;

    @Column(name = "paid_at")
    private Instant paidAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Payment() {
    }

    public Payment(UUID id, UUID orderId, BigDecimal amount, String currency, Instant now) {
        this.id = id;
        this.orderId = orderId;
        this.status = "PENDING";
        this.amount = amount;
        this.currency = currency;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getOrderId() {
        return orderId;
    }

    public String getStatus() {
        return status;
    }

    public BigDecimal getAmount() {
        return amount;
    }

    public String getCurrency() {
        return currency;
    }

    public String getProviderEventId() {
        return providerEventId;
    }

    public Instant getPaidAt() {
        return paidAt;
    }

    public void markSucceeded(String providerEventId, Instant now) {
        this.status = "SUCCEEDED";
        this.providerEventId = providerEventId;
        this.paidAt = now;
        this.updatedAt = now;
    }

    public void markFailed(String providerEventId, Instant now) {
        this.status = "FAILED";
        this.providerEventId = providerEventId;
        this.updatedAt = now;
    }

    public void markRefunded(Instant now) {
        this.status = "REFUNDED";
        this.updatedAt = now;
    }
}

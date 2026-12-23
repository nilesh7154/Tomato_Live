package com.tomatolive.order;

import com.tomatolive.dispatch.DispatchStatus;
import com.tomatolive.payment.PaymentStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "orders")
public class Order {

    @Id
    private UUID id;

    @Column(name = "customer_id", nullable = false)
    private UUID customerId;

    @Column(name = "restaurant_id", nullable = false)
    private UUID restaurantId;

    @Column(name = "assigned_rider_id")
    private UUID assignedRiderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private OrderStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "payment_status", nullable = false, length = 32)
    private PaymentStatus paymentStatus;

    @Enumerated(EnumType.STRING)
    @Column(name = "dispatch_status", nullable = false, length = 32)
    private DispatchStatus dispatchStatus;

    @Column(name = "total_amount", nullable = false, precision = 12, scale = 2)
    private BigDecimal totalAmount;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "delivery_lat", nullable = false)
    private double deliveryLat;

    @Column(name = "delivery_lng", nullable = false)
    private double deliveryLng;

    @Column(name = "delivery_address", length = 500)
    private String deliveryAddress;

    @Column(name = "placed_at", nullable = false)
    private Instant placedAt;

    @Column(name = "paid_at")
    private Instant paidAt;

    @Column(name = "accepted_at")
    private Instant acceptedAt;

    @Column(name = "ready_at")
    private Instant readyAt;

    @Column(name = "assigned_at")
    private Instant assignedAt;

    @Column(name = "picked_up_at")
    private Instant pickedUpAt;

    @Column(name = "delivered_at")
    private Instant deliveredAt;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "cancellation_reason", length = 500)
    private String cancellationReason;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Order() {
    }

    public Order(
            UUID id,
            UUID customerId,
            UUID restaurantId,
            BigDecimal totalAmount,
            String currency,
            double deliveryLat,
            double deliveryLng,
            String deliveryAddress,
            Instant now
    ) {
        this.id = id;
        this.customerId = customerId;
        this.restaurantId = restaurantId;
        this.status = OrderStatus.PLACED;
        this.paymentStatus = PaymentStatus.PENDING;
        this.dispatchStatus = DispatchStatus.NOT_STARTED;
        this.totalAmount = totalAmount;
        this.currency = currency;
        this.deliveryLat = deliveryLat;
        this.deliveryLng = deliveryLng;
        this.deliveryAddress = deliveryAddress;
        this.placedAt = now;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getCustomerId() {
        return customerId;
    }

    public UUID getRestaurantId() {
        return restaurantId;
    }

    public UUID getAssignedRiderId() {
        return assignedRiderId;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public PaymentStatus getPaymentStatus() {
        return paymentStatus;
    }

    public DispatchStatus getDispatchStatus() {
        return dispatchStatus;
    }

    public BigDecimal getTotalAmount() {
        return totalAmount;
    }

    public String getCurrency() {
        return currency;
    }

    public double getDeliveryLat() {
        return deliveryLat;
    }

    public double getDeliveryLng() {
        return deliveryLng;
    }

    public String getDeliveryAddress() {
        return deliveryAddress;
    }

    public Instant getPlacedAt() {
        return placedAt;
    }

    public Instant getPaidAt() {
        return paidAt;
    }

    public Instant getAcceptedAt() {
        return acceptedAt;
    }

    public Instant getReadyAt() {
        return readyAt;
    }

    public Instant getAssignedAt() {
        return assignedAt;
    }

    public Instant getPickedUpAt() {
        return pickedUpAt;
    }

    public Instant getDeliveredAt() {
        return deliveredAt;
    }

    public Instant getCancelledAt() {
        return cancelledAt;
    }

    public String getCancellationReason() {
        return cancellationReason;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void markPaid(Instant now) {
        this.paymentStatus = PaymentStatus.PAID;
        this.paidAt = now;
        this.updatedAt = now;
    }

    public void markPaymentFailed(Instant now) {
        this.paymentStatus = PaymentStatus.FAILED;
        this.updatedAt = now;
    }

    public void markAccepted(Instant now) {
        this.status = OrderStatus.ACCEPTED;
        this.acceptedAt = now;
        this.updatedAt = now;
    }

    public void markReady(Instant now) {
        this.status = OrderStatus.READY;
        this.readyAt = now;
        if (this.dispatchStatus == DispatchStatus.NOT_STARTED) {
            this.dispatchStatus = DispatchStatus.SEARCHING;
        }
        this.updatedAt = now;
    }

    public void markOfferSent(Instant now) {
        this.dispatchStatus = DispatchStatus.OFFER_SENT;
        this.updatedAt = now;
    }

    public void markSearching(Instant now) {
        this.dispatchStatus = DispatchStatus.SEARCHING;
        this.updatedAt = now;
    }

    public void markAssigned(UUID riderId, Instant now) {
        this.assignedRiderId = riderId;
        this.dispatchStatus = DispatchStatus.ASSIGNED;
        this.assignedAt = now;
        this.updatedAt = now;
    }

    public void markExhausted(Instant now) {
        this.dispatchStatus = DispatchStatus.EXHAUSTED;
        this.updatedAt = now;
    }

    public void markPickedUp(Instant now) {
        this.status = OrderStatus.PICKED_UP;
        this.pickedUpAt = now;
        this.updatedAt = now;
    }

    public void markDelivered(Instant now) {
        this.status = OrderStatus.DELIVERED;
        this.deliveredAt = now;
        this.updatedAt = now;
    }

    public void markCancelled(String reason, Instant now) {
        this.status = OrderStatus.CANCELLED;
        this.dispatchStatus = DispatchStatus.CANCELLED;
        if (this.paymentStatus == PaymentStatus.PAID) {
            this.paymentStatus = PaymentStatus.REFUNDED;
        }
        this.cancelledAt = now;
        this.cancellationReason = reason;
        this.updatedAt = now;
    }
}

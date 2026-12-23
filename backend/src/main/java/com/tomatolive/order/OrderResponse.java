package com.tomatolive.order;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.auth.UserRole;
import com.tomatolive.dispatch.DispatchStatus;
import com.tomatolive.payment.PaymentStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public record OrderResponse(
        UUID id,
        OrderStatus status,
        BigDecimal total,
        @JsonProperty("customer_id") UUID customerId,
        @JsonProperty("restaurant_id") UUID restaurantId,
        @JsonProperty("assigned_rider_id") UUID assignedRiderId,
        @JsonProperty("payment_status") PaymentStatus paymentStatus,
        @JsonProperty("dispatch_status") DispatchStatus dispatchStatus,
        String currency,
        @JsonProperty("delivery_lat") double deliveryLat,
        @JsonProperty("delivery_lng") double deliveryLng,
        @JsonProperty("delivery_address") String deliveryAddress,
        List<OrderItemView> items,
        @JsonProperty("placed_at") Instant placedAt,
        @JsonProperty("paid_at") Instant paidAt,
        @JsonProperty("accepted_at") Instant acceptedAt,
        @JsonProperty("ready_at") Instant readyAt,
        @JsonProperty("assigned_at") Instant assignedAt,
        @JsonProperty("picked_up_at") Instant pickedUpAt,
        @JsonProperty("delivered_at") Instant deliveredAt,
        @JsonProperty("cancelled_at") Instant cancelledAt,
        @JsonProperty("cancellation_reason") String cancellationReason,
        @JsonProperty("status_history") List<StatusHistoryView> statusHistory
) {
    public record OrderItemView(
            UUID id,
            @JsonProperty("item_name") String itemName,
            int quantity,
            @JsonProperty("unit_price") BigDecimal unitPrice,
            @JsonProperty("line_total") BigDecimal lineTotal
    ) {
    }

    public record StatusHistoryView(
            @JsonProperty("from_status") OrderStatus fromStatus,
            @JsonProperty("to_status") OrderStatus toStatus,
            @JsonProperty("changed_by_role") UserRole changedByRole,
            String reason,
            @JsonProperty("changed_at") Instant changedAt
    ) {
    }
}

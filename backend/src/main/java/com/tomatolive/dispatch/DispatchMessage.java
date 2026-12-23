package com.tomatolive.dispatch;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.UUID;

public record DispatchMessage(
        @JsonProperty("event_id") UUID eventId,
        @JsonProperty("order_id") UUID orderId,
        @JsonProperty("restaurant_id") UUID restaurantId,
        @JsonProperty("restaurant_lat") double restaurantLat,
        @JsonProperty("restaurant_lng") double restaurantLng,
        @JsonProperty("delivery_lat") double deliveryLat,
        @JsonProperty("delivery_lng") double deliveryLng,
        @JsonProperty("ready_at") Instant readyAt,
        @JsonProperty("attempt_number") int attemptNumber
) {
    public DispatchMessage withAttempt(int nextAttempt) {
        return new DispatchMessage(
                eventId,
                orderId,
                restaurantId,
                restaurantLat,
                restaurantLng,
                deliveryLat,
                deliveryLng,
                readyAt,
                nextAttempt
        );
    }
}

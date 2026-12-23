package com.tomatolive.tracking;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.tomatolive.dispatch.DispatchStatus;
import com.tomatolive.order.OrderStatus;

import java.time.Instant;
import java.util.UUID;

public record TrackingEventPayload(
        @JsonProperty("order_id") UUID orderId,
        OrderStatus status,
        @JsonProperty("dispatch_status") DispatchStatus dispatchStatus,
        @JsonProperty("rider_id") UUID riderId,
        Double lat,
        Double lng,
        @JsonProperty("eta_minutes") Integer etaMinutes,
        @JsonProperty("eta_is_estimate") boolean etaIsEstimate,
        @JsonProperty("location_stale") boolean locationStale,
        @JsonProperty("location_status") String locationStatus,
        Instant timestamp
) {
}

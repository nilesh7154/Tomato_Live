package com.tomatolive.dispatch;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.UUID;

public record OfferAcceptedResponse(
        @JsonProperty("offer_id") UUID offerId,
        @JsonProperty("order_id") UUID orderId,
        @JsonProperty("rider_id") UUID riderId,
        @JsonProperty("assignment_id") UUID assignmentId,
        OfferStatus status,
        @JsonProperty("dispatch_status") DispatchStatus dispatchStatus,
        @JsonProperty("assigned_at") Instant assignedAt
) {
}

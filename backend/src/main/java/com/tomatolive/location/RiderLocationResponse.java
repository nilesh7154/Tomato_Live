package com.tomatolive.location;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;
import java.util.UUID;

public record RiderLocationResponse(
        @JsonProperty("rider_id") UUID riderId,
        double lat,
        double lng,
        boolean updated,
        boolean stale,
        boolean online,
        Instant timestamp
) {
}

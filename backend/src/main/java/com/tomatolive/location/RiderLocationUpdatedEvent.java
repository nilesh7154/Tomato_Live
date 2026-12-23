package com.tomatolive.location;

import java.time.Instant;
import java.util.UUID;

public record RiderLocationUpdatedEvent(
        UUID riderId,
        double lat,
        double lng,
        Instant timestamp
) {
}

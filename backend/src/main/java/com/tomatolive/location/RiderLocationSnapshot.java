package com.tomatolive.location;

import java.time.Instant;
import java.util.UUID;

public record RiderLocationSnapshot(
        UUID riderId,
        double lat,
        double lng,
        Instant serverTimestamp,
        Instant clientTimestamp,
        boolean online
) {
}

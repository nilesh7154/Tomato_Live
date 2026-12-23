package com.tomatolive.location;

import java.time.Instant;
import java.util.UUID;

public record NearbyRider(
        UUID riderId,
        double distanceKm,
        double lat,
        double lng,
        Instant lastSeenAt
) {
}

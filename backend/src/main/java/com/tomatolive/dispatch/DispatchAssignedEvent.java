package com.tomatolive.dispatch;

import java.time.Instant;
import java.util.UUID;

public record DispatchAssignedEvent(
        UUID orderId,
        UUID riderId,
        Instant assignedAt
) {
}

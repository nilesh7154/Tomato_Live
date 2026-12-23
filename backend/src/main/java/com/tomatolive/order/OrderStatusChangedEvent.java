package com.tomatolive.order;

import java.time.Instant;
import java.util.UUID;

public record OrderStatusChangedEvent(
        UUID orderId,
        OrderStatus status,
        UUID assignedRiderId,
        Instant changedAt
) {
}

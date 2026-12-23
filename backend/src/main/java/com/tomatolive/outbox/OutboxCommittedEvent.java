package com.tomatolive.outbox;

import java.util.UUID;

public record OutboxCommittedEvent(UUID outboxEventId) {
}

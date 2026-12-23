package com.tomatolive.dispatch.scheduler;

import com.tomatolive.outbox.OutboxPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class OutboxPollingScheduler {

    private final OutboxPublisher outboxPublisher;

    public OutboxPollingScheduler(OutboxPublisher outboxPublisher) {
        this.outboxPublisher = outboxPublisher;
    }

    @Scheduled(fixedDelayString = "${app.dispatch.outbox-poll-interval-ms:500}")
    public void pollOutbox() {
        outboxPublisher.publishPendingBatch();
    }
}

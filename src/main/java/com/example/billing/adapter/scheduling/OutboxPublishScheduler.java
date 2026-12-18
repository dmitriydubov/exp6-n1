package com.example.billing.adapter.scheduling;

import com.example.billing.application.OutboxService;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Periodic background trigger for unpublished outbox event dispatch.
 */
public class OutboxPublishScheduler {

    private final OutboxService outboxService;

    public OutboxPublishScheduler(OutboxService outboxService) {
        this.outboxService = outboxService;
    }

    @Scheduled(
            fixedDelayString = "${billing.outbox.publish-interval}",
            initialDelayString = "${billing.outbox.publish-interval}"
    )
    public void runScheduledOutboxPublish() {
        outboxService.publishPendingBatch();
    }
}

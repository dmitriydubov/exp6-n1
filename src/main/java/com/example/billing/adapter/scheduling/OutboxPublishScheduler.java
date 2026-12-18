package com.example.billing.adapter.scheduling;

import com.example.billing.application.OutboxService;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Periodically publishes unpublished outbox events in sequence order.
 */
public class OutboxPublishScheduler {

    private final OutboxService outbox;

    public OutboxPublishScheduler(OutboxService outbox) {
        this.outbox = outbox;
    }

    @Scheduled(
            fixedDelayString = "${billing.outbox.publish-interval}",
            initialDelayString = "${billing.outbox.publish-interval}"
    )
    public void publishOutbox() {
        outbox.publishPending();
    }
}

package com.example.billing.application;

import com.example.billing.domain.OutboxEvent;
import java.util.List;

/**
 * Publishes pending outbox events in sequence order outside database transactions.
 */
public class OutboxService {

    private static final int BATCH_LIMIT = 100;

    private final OutboxEventRepository outbox;
    private final OutboxEventPublisher publisher;
    private final OutboxTransactionSteps txSteps;

    public OutboxService(
            OutboxEventRepository outbox,
            OutboxEventPublisher publisher,
            OutboxTransactionSteps txSteps
    ) {
        this.outbox = outbox;
        this.publisher = publisher;
        this.txSteps = txSteps;
    }

    public int publishPending() {
        List<OutboxEvent> batch = outbox.findUnpublished(BATCH_LIMIT);
        int published = 0;
        for (OutboxEvent event : batch) {
            publisher.publish(event);
            txSteps.markPublished(event.id());
            published++;
        }
        return published;
    }
}

package com.example.billing.application;

import com.example.billing.domain.OutboxEvent;
import java.util.List;

/**
 * Publishes pending outbox events in creation sequence outside database transactions.
 */
public class OutboxService {

    private static final int BATCH_LIMIT = 100;

    private final OutboxEventRepository outbox;
    private final OutboxPublisherPort publisher;
    private final OutboxTxWriter txWriter;

    public OutboxService(
            OutboxEventRepository outbox,
            OutboxPublisherPort publisher,
            OutboxTxWriter txWriter
    ) {
        this.outbox = outbox;
        this.publisher = publisher;
        this.txWriter = txWriter;
    }

    public int publishPendingBatch() {
        List<OutboxEvent> pending = outbox.findUnpublished(BATCH_LIMIT);
        int publishedCount = 0;
        for (OutboxEvent event : pending) {
            publisher.publish(event);
            txWriter.markPublished(event.id());
            publishedCount++;
        }
        return publishedCount;
    }
}

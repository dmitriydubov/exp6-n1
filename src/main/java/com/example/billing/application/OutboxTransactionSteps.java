package com.example.billing.application;

import java.time.Clock;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional step that records outbox publication timestamps.
 */
public class OutboxTransactionSteps {

    private final OutboxEventRepository outbox;
    private final Clock clock;

    public OutboxTransactionSteps(OutboxEventRepository outbox, Clock clock) {
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional
    public void markPublished(String eventId) {
        outbox.markPublished(eventId, clock.instant());
    }
}

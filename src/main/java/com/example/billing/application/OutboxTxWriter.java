package com.example.billing.application;

import java.time.Clock;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional writer marking an outbox event as published.
 */
public class OutboxTxWriter {

    private final OutboxEventRepository outbox;
    private final Clock clock;

    public OutboxTxWriter(OutboxEventRepository outbox, Clock clock) {
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional
    public void markPublished(String eventId) {
        outbox.markPublished(eventId, clock.instant());
    }
}

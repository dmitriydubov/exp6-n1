package com.example.billing.adapter.outbox;

import com.example.billing.application.OutboxEventPublisher;
import com.example.billing.domain.OutboxEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Publishes outbox events to the application log.
 */
public class LoggingOutboxPublisher implements OutboxEventPublisher {

    private static final Logger LOG = LoggerFactory.getLogger(LoggingOutboxPublisher.class);

    @Override
    public void publish(OutboxEvent event) {
        LOG.info("Published outbox event id={} seq={} eventType={} aggregateType={} aggregateId={} payload={}",
                event.id(),
                event.seq(),
                event.eventType(),
                event.aggregateType(),
                event.aggregateId(),
                event.payload());
    }
}

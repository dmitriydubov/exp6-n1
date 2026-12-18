package com.example.billing.adapter.outbox;

import com.example.billing.application.OutboxPublisherPort;
import com.example.billing.domain.OutboxEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Publishes outbox domain events to structured application logs.
 */
public class LoggingOutboxPublisher implements OutboxPublisherPort {

    private static final Logger LOG = LoggerFactory.getLogger(LoggingOutboxPublisher.class);

    @Override
    public void publish(OutboxEvent event) {
        LOG.info("Outbox event published id={} seq={} eventType={} aggregateType={} aggregateId={} payload={}",
                event.id(), event.seq(), event.eventType(),
                event.aggregateType(), event.aggregateId(), event.payload());
    }
}

package com.example.billing.application;

import com.example.billing.domain.OutboxEvent;

@FunctionalInterface
public interface OutboxPublisherPort {

    void publish(OutboxEvent event);
}

package com.example.billing.domain;

import java.time.Instant;

public record OutboxEvent(
        String id,
        long seq,
        String aggregateType,
        String aggregateId,
        String eventType,
        String payload,
        Instant createdAt,
        Instant publishedAt
) {

    public OutboxEvent(
            String id,
            String aggregateType,
            String aggregateId,
            String eventType,
            String payload,
            Instant createdAt
    ) {
        this(id, 0L, aggregateType, aggregateId, eventType, payload, createdAt, null);
    }
}

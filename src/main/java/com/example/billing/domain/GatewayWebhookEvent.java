package com.example.billing.domain;

import java.time.Instant;

public record GatewayWebhookEvent(
        String eventId,
        String eventType,
        String merchantReference,
        String chargeId,
        Instant occurredAt,
        Instant receivedAt
) {
}

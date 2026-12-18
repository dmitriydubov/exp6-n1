package com.example.billing.application;

import java.time.Instant;

public record ParsedWebhookEvent(
        String eventId,
        WebhookEventType type,
        String rawType,
        String chargeId,
        String merchantReference,
        Instant occurredAt,
        String declineCode
) {
}

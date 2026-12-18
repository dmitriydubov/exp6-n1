package com.example.billing.application;

import com.example.billing.domain.WebhookEventType;
import java.time.Instant;

public record WebhookCommand(
        String eventId,
        WebhookEventType type,
        String chargeId,
        String merchantReference,
        Instant occurredAt,
        String declineCode
) {

    public String declineReason() {
        return "DECLINED:" + (declineCode == null ? "" : declineCode);
    }
}

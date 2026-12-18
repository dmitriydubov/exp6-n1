package com.example.billing.application;

import com.example.billing.domain.WebhookOutcomeKind;

public record WebhookResult(
        String eventId,
        WebhookOutcomeKind outcome
) {
}

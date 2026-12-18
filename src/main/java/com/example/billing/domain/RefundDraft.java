package com.example.billing.domain;

import java.time.Instant;

public record RefundDraft(
        String id,
        String paymentId,
        String idempotencyKey,
        Money amount,
        Instant createdAt
) {
}

package com.example.billing.application;

import com.example.billing.domain.Money;

public record CreateRefundCommand(
        String paymentId,
        String idempotencyKey,
        Money amount
) {
}

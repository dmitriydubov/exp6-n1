package com.example.billing.domain;

import java.time.Instant;

public record Payment(
        String id,
        String invoiceId,
        String accountId,
        String idempotencyKey,
        Money amount,
        Money refundedAmount,
        PaymentStatus status,
        String chargeId,
        String failureReason,
        int attempts,
        Instant createdAt,
        Instant updatedAt
) {

    public Payment(
            String id,
            String invoiceId,
            String accountId,
            String idempotencyKey,
            Money amount,
            Instant createdAt
    ) {
        this(id, invoiceId, accountId, idempotencyKey, amount, Money.ZERO,
                PaymentStatus.PENDING, null, null, 0, createdAt, createdAt);
    }

    public Payment withPendingAttempt(String nextChargeId, int nextAttempts, Instant now) {
        return new Payment(id, invoiceId, accountId, idempotencyKey, amount, refundedAmount,
                PaymentStatus.PENDING, nextChargeId, null, nextAttempts, createdAt, now);
    }

    public Payment markSucceeded(String nextChargeId, int nextAttempts, Instant now) {
        return new Payment(id, invoiceId, accountId, idempotencyKey, amount, refundedAmount,
                PaymentStatus.SUCCEEDED, nextChargeId, null, nextAttempts, createdAt, now);
    }

    public Payment markFailed(String nextChargeId, String reason, int nextAttempts, Instant now) {
        return new Payment(id, invoiceId, accountId, idempotencyKey, amount, refundedAmount,
                PaymentStatus.FAILED, nextChargeId, reason, nextAttempts, createdAt, now);
    }

    public Payment applyRefund(Money refundAmount, Instant now) {
        Money nextRefunded = refundedAmount.add(refundAmount);
        PaymentStatus nextStatus = nextRefunded.equals(amount)
                ? PaymentStatus.REFUNDED
                : PaymentStatus.PARTIALLY_REFUNDED;
        return new Payment(id, invoiceId, accountId, idempotencyKey, amount, nextRefunded,
                nextStatus, chargeId, failureReason, attempts, createdAt, now);
    }
}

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

    public Payment withPendingProgress(String nextChargeId, int nextAttempts, Instant now) {
        return new Payment(id, invoiceId, accountId, idempotencyKey, amount, refundedAmount,
                PaymentStatus.PENDING, nextChargeId, null, nextAttempts, createdAt, now);
    }

    public Payment withSucceeded(String nextChargeId, int nextAttempts, Instant now) {
        return new Payment(id, invoiceId, accountId, idempotencyKey, amount, refundedAmount,
                PaymentStatus.SUCCEEDED, nextChargeId, null, nextAttempts, createdAt, now);
    }

    public Payment withFailed(PaymentFailure failure, Instant now) {
        return new Payment(id, invoiceId, accountId, idempotencyKey, amount, refundedAmount,
                PaymentStatus.FAILED, failure.chargeId(), failure.reason(), failure.attempts(), createdAt, now);
    }

    public Payment withRefundProgress(Money nextRefunded, PaymentStatus nextStatus, Instant now) {
        return new Payment(id, invoiceId, accountId, idempotencyKey, amount, nextRefunded,
                nextStatus, chargeId, failureReason, attempts, createdAt, now);
    }
}

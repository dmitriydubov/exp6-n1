package com.example.billing.domain;

import java.time.Instant;

public record Refund(
        String id,
        String paymentId,
        String idempotencyKey,
        Money amount,
        RefundStatus status,
        String gatewayRefundId,
        String failureReason,
        Instant createdAt,
        Instant updatedAt
) {

    public Refund(
            String id,
            String paymentId,
            String idempotencyKey,
            Money amount,
            Instant createdAt
    ) {
        this(id, paymentId, idempotencyKey, amount, RefundStatus.PENDING, null, null, createdAt, createdAt);
    }

    public Refund markSucceeded(String nextGatewayId, Instant now) {
        return new Refund(id, paymentId, idempotencyKey, amount,
                RefundStatus.SUCCEEDED, nextGatewayId, null, createdAt, now);
    }

    public Refund markFailed(String nextGatewayId, String reason, Instant now) {
        return new Refund(id, paymentId, idempotencyKey, amount,
                RefundStatus.FAILED, nextGatewayId, reason, createdAt, now);
    }
}

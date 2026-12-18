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

    public Refund withSucceeded(String nextGatewayRefundId, Instant now) {
        return new Refund(id, paymentId, idempotencyKey, amount,
                RefundStatus.SUCCEEDED, nextGatewayRefundId, null, createdAt, now);
    }

    public Refund withFailed(String nextGatewayRefundId, String nextFailureReason, Instant now) {
        return new Refund(id, paymentId, idempotencyKey, amount,
                RefundStatus.FAILED, nextGatewayRefundId, nextFailureReason, createdAt, now);
    }
}

package com.example.billing.domain;

import java.time.Instant;

/**
 * Pure domain transitions for payment refunds.
 */
public final class RefundPolicy {

    private RefundPolicy() {
    }

    public static Refund createPending(RefundDraft draft) {
        return new Refund(draft.id(), draft.paymentId(), draft.idempotencyKey(), draft.amount(),
                RefundStatus.PENDING, null, null, draft.createdAt(), draft.createdAt());
    }

    public static Refund markSucceeded(Refund current, String gatewayRefundId, Instant now) {
        return current.withSucceeded(gatewayRefundId, now);
    }

    public static Refund markFailed(Refund current, String gatewayRefundId, String failureReason, Instant now) {
        return current.withFailed(gatewayRefundId, failureReason, now);
    }
}

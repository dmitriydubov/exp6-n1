package com.example.billing.domain;

import java.time.Instant;

/**
 * Pure domain transitions and monetary calculations for invoice payments.
 */
public final class PaymentPolicy {

    private PaymentPolicy() {
    }

    public static Payment createPending(String id, Invoice invoice, String idempotencyKey, Instant now) {
        return new Payment(id, invoice.id(), invoice.accountId(), idempotencyKey,
                invoice.total(), Money.ZERO, PaymentStatus.PENDING, null, null, 0, now, now);
    }

    public static Payment withPendingProgress(Payment current, String chargeId, int attempts, Instant now) {
        return current.withPendingProgress(chargeId, attempts, now);
    }

    public static Payment markSucceeded(Payment current, String chargeId, int attempts, Instant now) {
        return current.withSucceeded(chargeId, attempts, now);
    }

    public static Payment markFailed(Payment current, PaymentFailure failure, Instant now) {
        return current.withFailed(failure, now);
    }

    public static Payment applyRefund(Payment current, Money refundAmount, Instant now) {
        Money nextRefunded = current.refundedAmount().add(refundAmount);
        PaymentStatus nextStatus = nextRefunded.equals(current.amount())
                ? PaymentStatus.REFUNDED : PaymentStatus.PARTIALLY_REFUNDED;
        return current.withRefundProgress(nextRefunded, nextStatus, now);
    }

    public static boolean isRefundable(PaymentStatus status) {
        return status == PaymentStatus.SUCCEEDED || status == PaymentStatus.PARTIALLY_REFUNDED;
    }

    public static Money refundableBalance(Payment payment, Money pendingRefundsTotal) {
        return payment.amount().subtract(payment.refundedAmount()).subtract(pendingRefundsTotal);
    }

    public static String declinedReason(String declineCode) {
        return "DECLINED:" + (declineCode == null ? "" : declineCode);
    }

    public static String gatewayRejectedReason(int httpStatus) {
        return "GATEWAY_REJECTED:" + httpStatus;
    }
}

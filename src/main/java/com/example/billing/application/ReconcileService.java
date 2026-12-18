package com.example.billing.application;

import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Reconciles stuck PENDING payments and refunds outside database transactions.
 */
public class ReconcileService {

    private static final int BATCH_LIMIT = 100;

    private final PaymentGatewayPort gateway;
    private final PaymentTxWriter paymentTxWriter;
    private final RefundTxWriter refundTxWriter;
    private final Duration stuckAfter;
    private final Clock clock;

    public ReconcileService(
            PaymentGatewayPort gateway,
            PaymentTxWriter paymentTxWriter,
            RefundTxWriter refundTxWriter,
            Duration stuckAfter,
            Clock clock
    ) {
        this.gateway = gateway;
        this.paymentTxWriter = paymentTxWriter;
        this.refundTxWriter = refundTxWriter;
        this.stuckAfter = stuckAfter;
        this.clock = clock;
    }

    public ReconcileResult reconcile() {
        Instant cutoff = clock.instant().minus(stuckAfter);
        Tally tally = new Tally();
        List<Payment> stuckPayments = paymentTxWriter.findStuckPending(cutoff, BATCH_LIMIT);
        for (Payment payment : stuckPayments) {
            reconcilePayment(payment.id(), tally);
        }
        List<Refund> stuckRefunds = refundTxWriter.findStuckPending(cutoff, BATCH_LIMIT);
        for (Refund refund : stuckRefunds) {
            reconcileRefund(refund.id(), tally);
        }
        return tally.toResult();
    }

    private void reconcilePayment(String paymentId, Tally tally) {
        tally.checked++;
        GatewayStatusOutcome status = gateway.getChargeStatus(paymentId);
        switch (status.kind()) {
            case SUCCEEDED -> tally.onSuccess(paymentTxWriter.settleAsyncSucceeded(paymentId, status.chargeId(), null));
            case DECLINED, NOT_FOUND -> tally.onFailure(
                    paymentTxWriter.settleAsyncFailed(paymentId, status.chargeId(), status.failureReason()));
            default -> tally.stillPending++;
        }
    }

    private void reconcileRefund(String refundId, Tally tally) {
        tally.checked++;
        GatewayRefundStatusOutcome status = gateway.getRefundStatus(refundId);
        switch (status.kind()) {
            case SUCCEEDED -> tally.onSuccess(refundTxWriter.settleFromReconcile(refundId, status));
            case FAILED, NOT_FOUND -> tally.onFailure(refundTxWriter.settleFromReconcile(refundId, status));
            default -> tally.stillPending++;
        }
    }

    private static final class Tally {
        private int checked;
        private int succeeded;
        private int failed;
        private int stillPending;

        private void onSuccess(boolean applied) {
            if (applied) {
                succeeded++;
            }
        }

        private void onFailure(boolean applied) {
            if (applied) {
                failed++;
            }
        }

        private ReconcileResult toResult() {
            return new ReconcileResult(checked, succeeded, failed, stillPending);
        }
    }
}

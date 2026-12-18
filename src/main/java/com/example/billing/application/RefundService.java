package com.example.billing.application;

import com.example.billing.domain.Money;
import com.example.billing.domain.Refund;
import java.util.List;

/**
 * Orchestrates idempotent partial and full payment refunds outside database transactions.
 */
public class RefundService {

    private final RefundTxWriter txWriter;
    private final PaymentGatewayPort gateway;
    private final GatewayRetryRunner retryRunner;
    private final PaymentRepository payments;
    private final RefundRepository refunds;

    public RefundService(
            RefundTxWriter txWriter,
            PaymentGatewayPort gateway,
            GatewayRetryRunner retryRunner,
            PaymentRepository payments,
            RefundRepository refunds
    ) {
        this.txWriter = txWriter;
        this.gateway = gateway;
        this.retryRunner = retryRunner;
        this.payments = payments;
        this.refunds = refunds;
    }

    public RefundWriteResult createRefund(String rawPaymentId, String rawIdempotencyKey, String rawAmount) {
        String paymentId = InputValidator.requireKey(rawPaymentId, "paymentId");
        String idempotencyKey = InputValidator.requireKey(rawIdempotencyKey, "idempotencyKey");
        Money amount = RefundAmountValidator.requireRefundAmount(rawAmount, "amount");
        RefundTxWriter.RefundReservation reserved =
                txWriter.reserveOrReplay(new CreateRefundCommand(paymentId, idempotencyKey, amount));
        if (reserved.replayed()) {
            return new RefundWriteResult(reserved.refund(), true);
        }
        GatewayRefundCommand cmd = new GatewayRefundCommand(reserved.refund().id(), reserved.chargeId(), amount);
        GatewayRetryRunner.AttemptResult<GatewayRefundOutcome> attempt =
                retryRunner.execute(() -> gateway.refund(cmd), GatewayRefundOutcome::isTransient);
        Refund settled = txWriter.applyRefundResult(reserved.refund().id(), attempt.outcome());
        return new RefundWriteResult(settled, false);
    }

    public List<Refund> listByPayment(String rawPaymentId) {
        String paymentId = InputValidator.requireKey(rawPaymentId, "paymentId");
        payments.findById(paymentId).orElseThrow(() -> BillingException.notFound(paymentId));
        return refunds.findByPayment(paymentId);
    }
}

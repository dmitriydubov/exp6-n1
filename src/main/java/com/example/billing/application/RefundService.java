package com.example.billing.application;

import com.example.billing.domain.Refund;
import java.util.List;

/**
 * Orchestrates partial payment refunds outside DB transactions and refund queries.
 */
public class RefundService {

    private final RefundSettlementSteps settlement;
    private final PaymentService payments;
    private final RefundRepository refunds;
    private final GatewayOperationRunner gatewayRunner;

    public RefundService(
            RefundSettlementSteps settlement,
            PaymentService payments,
            RefundRepository refunds,
            GatewayOperationRunner gatewayRunner
    ) {
        this.settlement = settlement;
        this.payments = payments;
        this.refunds = refunds;
        this.gatewayRunner = gatewayRunner;
    }

    public List<Refund> listByPayment(String rawPaymentId) {
        String paymentId = payments.getById(rawPaymentId).id();
        return refunds.findByPaymentId(paymentId);
    }

    public RefundWriteResult createRefund(CreateRefundCommand cmd) {
        PaymentInputValidator.ValidatedRefund valid = PaymentInputValidator.requireRefund(cmd);
        RefundInitiation initiated = settlement.initiateRefund(
                valid.paymentId(), valid.idempotencyKey(), valid.amount());
        if (initiated.replayed()) {
            return new RefundWriteResult(initiated.refund(), true);
        }
        Refund pending = initiated.refund();
        RetryAttemptResult<GatewayRefundOutcome> attempt = gatewayRunner.refund(pending, initiated.chargeId());
        Refund settled = settlement.recordRefundOutcome(pending, attempt.outcome());
        return new RefundWriteResult(settled, false);
    }
}

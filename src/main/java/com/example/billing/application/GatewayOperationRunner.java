package com.example.billing.application;

import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;

/**
 * Executes payment gateway charge, refund, and reconciliation calls with configured retry policy.
 */
public class GatewayOperationRunner {

    private final PaymentGatewayClient gateway;
    private final GatewayRetryExecutor retries;

    public GatewayOperationRunner(PaymentGatewayClient gateway, GatewayRetryExecutor retries) {
        this.gateway = gateway;
        this.retries = retries;
    }

    public RetryAttemptResult<GatewayChargeOutcome> charge(Payment pending) {
        GatewayChargeCommand request = new GatewayChargeCommand(pending.id(), pending.invoiceId(), pending.amount());
        return retries.execute(() -> gateway.createCharge(request), GatewayChargeOutcome::isTransient);
    }

    public RetryAttemptResult<GatewayRefundOutcome> refund(Refund pending, String chargeId) {
        GatewayRefundCommand request = new GatewayRefundCommand(pending.id(), chargeId, pending.amount());
        return retries.execute(() -> gateway.createRefund(request), GatewayRefundOutcome::isTransient);
    }

    public GatewayChargeOutcome fetchChargeStatus(String paymentId) {
        return gateway.fetchChargeStatus(paymentId);
    }

    public GatewayRefundOutcome fetchRefundStatus(String refundId) {
        return gateway.fetchRefundStatus(refundId);
    }
}

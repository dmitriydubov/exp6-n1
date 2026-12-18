package com.example.billing.application;

public interface PaymentGatewayClient {

    GatewayChargeOutcome createCharge(GatewayChargeCommand command);

    GatewayChargeOutcome fetchChargeStatus(String paymentId);

    GatewayRefundOutcome createRefund(GatewayRefundCommand command);

    GatewayRefundOutcome fetchRefundStatus(String refundId);
}

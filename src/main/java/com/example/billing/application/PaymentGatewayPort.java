package com.example.billing.application;

public interface PaymentGatewayPort {

    GatewayChargeOutcome charge(GatewayChargeCommand command);

    GatewayStatusOutcome getChargeStatus(String merchantReference);

    GatewayRefundOutcome refund(GatewayRefundCommand command);

    GatewayRefundStatusOutcome getRefundStatus(String merchantReference);
}

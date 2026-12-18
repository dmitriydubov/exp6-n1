package com.example.billing.application;

import com.example.billing.domain.Money;

public record GatewayChargeCommand(
        String paymentId,
        String invoiceId,
        Money amount
) {
}

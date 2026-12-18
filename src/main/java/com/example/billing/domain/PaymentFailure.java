package com.example.billing.domain;

public record PaymentFailure(
        String chargeId,
        String reason,
        int attempts
) {
}

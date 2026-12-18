package com.example.billing.application;

public record ReconciliationTargets(
        PaymentRepository payments,
        RefundRepository refunds,
        PaymentSettlementSteps paymentSteps,
        RefundSettlementSteps refundSteps
) {
}

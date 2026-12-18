package com.example.billing.application;

import com.example.billing.domain.Payment;
import java.util.List;

/**
 * Orchestrates invoice payment initiation, gateway retries outside DB transactions, and queries.
 */
public class PaymentService {

    private final PaymentSettlementSteps settlement;
    private final PaymentRepository payments;
    private final InvoiceService invoices;
    private final GatewayOperationRunner gatewayRunner;

    public PaymentService(
            PaymentSettlementSteps settlement,
            PaymentRepository payments,
            InvoiceService invoices,
            GatewayOperationRunner gatewayRunner
    ) {
        this.settlement = settlement;
        this.payments = payments;
        this.invoices = invoices;
        this.gatewayRunner = gatewayRunner;
    }

    public Payment getById(String rawPaymentId) {
        String id = InputValidator.requireKey(rawPaymentId, "paymentId");
        return SettlementSupport.requireFound(payments.findById(id), id);
    }

    public List<Payment> listByInvoice(String rawInvoiceId) {
        String invoiceId = invoices.getById(rawInvoiceId).id();
        return payments.findByInvoiceId(invoiceId);
    }

    public PaymentWriteResult createPayment(CreatePaymentCommand cmd) {
        PaymentInputValidator.IdempotentTarget target = PaymentInputValidator.requireIdempotentTarget(
                cmd.invoiceId(), "invoiceId", cmd.idempotencyKey());
        PaymentWriteResult initiated = settlement.initiatePayment(target.parentId(), target.idempotencyKey());
        if (initiated.replayed()) {
            return initiated;
        }
        return executeCharge(initiated.payment());
    }

    private PaymentWriteResult executeCharge(Payment pending) {
        RetryAttemptResult<GatewayChargeOutcome> attempt = gatewayRunner.charge(pending);
        Payment settled = settlement.recordChargeOutcome(pending, attempt.outcome(), attempt.attempts());
        return new PaymentWriteResult(settled, false);
    }
}

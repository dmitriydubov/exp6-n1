package com.example.billing.application;

import com.example.billing.domain.Payment;
import java.util.List;

/**
 * Orchestrates idempotent invoice payment creation outside database transactions.
 */
public class PaymentService {

    private final PaymentTxWriter txWriter;
    private final PaymentGatewayPort gateway;
    private final GatewayRetryRunner retryRunner;
    private final InvoiceRepository invoices;
    private final PaymentRepository payments;

    public PaymentService(
            PaymentTxWriter txWriter,
            PaymentGatewayPort gateway,
            GatewayRetryRunner retryRunner,
            InvoiceRepository invoices,
            PaymentRepository payments
    ) {
        this.txWriter = txWriter;
        this.gateway = gateway;
        this.retryRunner = retryRunner;
        this.invoices = invoices;
        this.payments = payments;
    }

    public PaymentWriteResult createPayment(String rawInvoiceId, String rawIdempotencyKey) {
        String invoiceId = InputValidator.requireKey(rawInvoiceId, "invoiceId");
        String idempotencyKey = InputValidator.requireKey(rawIdempotencyKey, "idempotencyKey");
        PaymentWriteResult reserved = txWriter.reserveOrReplay(invoiceId, idempotencyKey);
        if (reserved.replayed()) {
            return reserved;
        }
        Payment pending = reserved.payment();
        GatewayChargeCommand cmd = new GatewayChargeCommand(pending.id(), pending.invoiceId(), pending.amount());
        GatewayRetryRunner.AttemptResult<GatewayChargeOutcome> attempt =
                retryRunner.execute(() -> gateway.charge(cmd), GatewayChargeOutcome::isTransient);
        Payment settled = txWriter.applyChargeResult(pending.id(), attempt.outcome(), attempt.attempts());
        return new PaymentWriteResult(settled, false);
    }

    public Payment getById(String rawPaymentId) {
        String paymentId = InputValidator.requireKey(rawPaymentId, "paymentId");
        return payments.findById(paymentId).orElseThrow(() -> BillingException.notFound(paymentId));
    }

    public List<Payment> listByInvoice(String rawInvoiceId) {
        return payments.findByInvoice(requireExistingInvoiceId(rawInvoiceId));
    }

    private String requireExistingInvoiceId(String rawInvoiceId) {
        String invoiceId = InputValidator.requireKey(rawInvoiceId, "invoiceId");
        if (invoices.findById(invoiceId).isEmpty()) {
            throw BillingException.notFound(invoiceId);
        }
        return invoiceId;
    }
}

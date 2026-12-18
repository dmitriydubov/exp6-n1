package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.Payment;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Short transactional persistence steps for invoice payments, outbox records, and audit events.
 */
public class PaymentTxWriter {

    private static final String ENTITY_INVOICE = "INVOICE";
    private static final String ENTITY_PAYMENT = "PAYMENT";

    private final InvoiceRepository invoices;
    private final PaymentRepository payments;
    private final OutboxEventRepository outbox;
    private final AuditService audit;
    private final IdGenerator ids;
    private final Clock clock;

    private record LockedPayment(Invoice invoice, Payment payment) {
    }

    public PaymentTxWriter(
            InvoiceRepository invoices,
            PaymentRepository payments,
            OutboxEventRepository outbox,
            AuditService audit,
            IdGenerator ids,
            Clock clock
    ) {
        this.invoices = invoices;
        this.payments = payments;
        this.outbox = outbox;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public PaymentWriteResult reserveOrReplay(String invoiceId, String idempotencyKey) {
        Invoice invoice = invoices.findByIdForUpdate(invoiceId)
                .orElseThrow(() -> BillingException.notFound(invoiceId));
        Optional<Payment> existing = payments.findByInvoiceAndKey(invoiceId, idempotencyKey);
        if (existing.isPresent()) {
            return new PaymentWriteResult(existing.get(), true);
        }
        ensureOpenWithoutPending(invoice);
        Payment candidate = new Payment(
                ids.nextId(), invoice.id(), invoice.accountId(), idempotencyKey, invoice.total(), clock.instant());
        if (!payments.insertIfAbsent(candidate)) {
            return new PaymentWriteResult(payments.findByInvoiceAndKey(invoiceId, idempotencyKey).orElseThrow(), true);
        }
        return new PaymentWriteResult(candidate, false);
    }

    private void ensureOpenWithoutPending(Invoice invoice) {
        if (invoice.status() != InvoiceStatus.OPEN) {
            throw BillingException.unprocessable("INVOICE_NOT_OPEN", invoice.status().name());
        }
        Optional<Payment> pending = payments.findPendingByInvoiceId(invoice.id());
        if (pending.isPresent()) {
            throw BillingException.conflict("PAYMENT_IN_PROGRESS", pending.get().id());
        }
    }

    public List<Payment> findStuckPending(Instant cutoff, int limit) {
        return payments.findStuckPending(cutoff, limit);
    }

    @Transactional
    public Payment applyChargeResult(String paymentId, GatewayChargeOutcome outcome, int attempts) {
        LockedPayment locked = lockInvoiceAndPayment(paymentId);
        return switch (outcome.kind()) {
            case SUCCEEDED -> finishChargeSucceeded(locked.invoice(), locked.payment(), outcome.chargeId(), attempts);
            case DECLINED, REJECTED -> finishChargeFailed(locked.payment(), outcome, attempts);
            case PENDING, TRANSIENT_ERROR -> finishChargePending(locked.payment(), outcome.chargeId(), attempts);
        };
    }

    private Payment finishChargeSucceeded(Invoice invoice, Payment current, String chargeId, int attempts) {
        Instant now = clock.instant();
        Payment updated = current.markSucceeded(chargeId, attempts, now);
        if (!payments.completeChargeFromPending(updated)) {
            return payments.findById(current.id()).orElseThrow();
        }
        recordInvoicePaid(invoice, updated, now, now);
        return updated;
    }

    private Payment finishChargeFailed(Payment current, GatewayChargeOutcome outcome, int attempts) {
        Instant now = clock.instant();
        Payment updated = current.markFailed(outcome.chargeId(), outcome.failureReason(), attempts, now);
        if (!payments.completeChargeFromPending(updated)) {
            return payments.findById(current.id()).orElseThrow();
        }
        recordPaymentFailed(updated, now);
        return updated;
    }

    private Payment finishChargePending(Payment current, String chargeId, int attempts) {
        Instant now = clock.instant();
        Payment updated = current.withPendingAttempt(chargeId, attempts, now);
        if (!payments.completeChargeFromPending(updated)) {
            return payments.findById(current.id()).orElseThrow();
        }
        return updated;
    }

    @Transactional
    public boolean settleAsyncSucceeded(String paymentId, String chargeId, Instant paidAtOverride) {
        LockedPayment locked = lockInvoiceAndPayment(paymentId);
        Instant now = clock.instant();
        Payment updated = locked.payment().markSucceeded(chargeId, locked.payment().attempts(), now);
        if (!payments.resolveAsyncFromPending(updated)) {
            return false;
        }
        recordInvoicePaid(locked.invoice(), updated, paidAtOverride == null ? now : paidAtOverride, now);
        return true;
    }

    @Transactional
    public boolean settleAsyncFailed(String paymentId, String chargeId, String reason) {
        LockedPayment locked = lockInvoiceAndPayment(paymentId);
        Instant now = clock.instant();
        Payment updated = locked.payment().markFailed(chargeId, reason, locked.payment().attempts(), now);
        if (!payments.resolveAsyncFromPending(updated)) {
            return false;
        }
        recordPaymentFailed(updated, now);
        return true;
    }

    private LockedPayment lockInvoiceAndPayment(String paymentId) {
        Payment initial = payments.findById(paymentId).orElseThrow();
        Invoice invoice = invoices.findByIdForUpdate(initial.invoiceId()).orElseThrow();
        return new LockedPayment(invoice, payments.findById(paymentId).orElseThrow());
    }

    private void recordInvoicePaid(Invoice invoice, Payment payment, Instant paidAt, Instant now) {
        invoices.updateStatusIfOpen(invoice.id(), InvoiceStatus.PAID, paidAt);
        String payload = OutboxPayloads.invoicePaid(invoice.subscriptionId(), payment, paidAt);
        outbox.insert(new OutboxEvent(ids.nextId(), ENTITY_INVOICE, invoice.id(), "INVOICE_PAID", payload, now));
        audit.append(ENTITY_PAYMENT, payment.id(), "PAYMENT_SUCCEEDED",
                "invoiceId=" + invoice.id() + ",amount=" + payment.amount() + ",chargeId=" + payment.chargeId());
        audit.append(ENTITY_INVOICE, invoice.id(), "INVOICE_PAID", "total=" + invoice.total());
    }

    private void recordPaymentFailed(Payment payment, Instant now) {
        String payload = OutboxPayloads.paymentFailed(payment.id(), payment.invoiceId(), payment.failureReason());
        outbox.insert(new OutboxEvent(ids.nextId(), ENTITY_PAYMENT, payment.id(), "PAYMENT_FAILED", payload, now));
    }
}

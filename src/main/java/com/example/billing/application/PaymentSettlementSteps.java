package com.example.billing.application;

import com.example.billing.application.SettlementSupport.LockedPair;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentFailure;
import com.example.billing.domain.PaymentPolicy;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional persistence steps for payment initiation and settlement.
 */
public class PaymentSettlementSteps {

    private final InvoiceRepository invoices;
    private final PaymentRepository payments;
    private final SettlementJournal journal;
    private final Clock clock;

    public PaymentSettlementSteps(
            InvoiceRepository invoices,
            PaymentRepository payments,
            SettlementJournal journal,
            Clock clock
    ) {
        this.invoices = invoices;
        this.payments = payments;
        this.journal = journal;
        this.clock = clock;
    }

    @Transactional
    public PaymentWriteResult initiatePayment(String invoiceId, String idempotencyKey) {
        Invoice invoice = SettlementSupport.requireFound(invoices.findByIdForUpdate(invoiceId), invoiceId);
        Optional<Payment> existing = payments.findByIdempotencyKey(invoice.id(), idempotencyKey);
        if (existing.isPresent()) {
            return new PaymentWriteResult(existing.get(), true);
        }
        InvoicePaymentGuard.ensureOpenAndIdle(invoice, payments);
        return insertOrReload(invoice, idempotencyKey);
    }

    @Transactional
    public Payment recordChargeOutcome(Payment pending, GatewayChargeOutcome outcome, int attempts) {
        LockedPair<Invoice, Payment> pair = lockForPayment(pending);
        return applyChargeOutcome(pair.parent(), pair.child(), outcome, attempts);
    }

    @Transactional
    public ReconcileTransition reconcileChargeOutcome(Payment target, GatewayChargeOutcome outcome) {
        LockedPair<Invoice, Payment> pair = lockForPayment(target);
        return applyReconcileOutcome(pair.parent(), pair.child(), outcome);
    }

    boolean applyWebhookTransition(Invoice invoice, Payment current, ParsedWebhookEvent event) {
        Instant now = clock.instant();
        if (event.type() == WebhookEventType.CHARGE_SUCCEEDED) {
            Payment succeeded = PaymentPolicy.markSucceeded(current, event.chargeId(), current.attempts(), now);
            return trySettleSucceeded(invoice, succeeded, event.occurredAt(), now);
        }
        PaymentFailure failure = new PaymentFailure(
                event.chargeId(), PaymentPolicy.declinedReason(event.declineCode()), current.attempts());
        return trySettleFailed(PaymentPolicy.markFailed(current, failure, now), now);
    }

    private Payment applyChargeOutcome(
            Invoice invoice, Payment current, GatewayChargeOutcome outcome, int attempts) {
        Instant now = clock.instant();
        return switch (outcome.kind()) {
            case SUCCEEDED -> {
                Payment updated = PaymentPolicy.markSucceeded(current, outcome.chargeId(), attempts, now);
                yield returnIfApplied(trySettleSucceeded(invoice, updated, now, now), updated);
            }
            case DECLINED -> failCharge(current, outcome.chargeId(),
                    PaymentPolicy.declinedReason(outcome.declineCode()), attempts);
            case REJECTED -> failCharge(current, null,
                    PaymentPolicy.gatewayRejectedReason(outcome.httpStatus()), attempts);
            case PENDING, TRANSIENT, NOT_FOUND -> {
                Payment updated = PaymentPolicy.withPendingProgress(current, outcome.chargeId(), attempts, now);
                yield returnIfApplied(payments.transitionFromPending(updated), updated);
            }
        };
    }

    private Payment failCharge(Payment current, String chargeId, String reason, int attempts) {
        Instant now = clock.instant();
        Payment updated = PaymentPolicy.markFailed(current, new PaymentFailure(chargeId, reason, attempts), now);
        return returnIfApplied(trySettleFailed(updated, now), updated);
    }

    private ReconcileTransition applyReconcileOutcome(
            Invoice invoice, Payment current, GatewayChargeOutcome outcome) {
        Instant now = clock.instant();
        return switch (outcome.kind()) {
            case SUCCEEDED -> ReconcileTransition.fromApplied(trySettleSucceeded(invoice,
                    PaymentPolicy.markSucceeded(current, outcome.chargeId(), current.attempts(), now), now, now),
                    ReconcileTransition.SUCCEEDED);
            case DECLINED -> ReconcileTransition.fromApplied(trySettleFailed(PaymentPolicy.markFailed(current,
                    new PaymentFailure(outcome.chargeId(), PaymentPolicy.declinedReason(outcome.declineCode()),
                            current.attempts()), now), now), ReconcileTransition.FAILED);
            case NOT_FOUND -> ReconcileTransition.fromApplied(trySettleFailed(PaymentPolicy.markFailed(current,
                    new PaymentFailure(current.chargeId(), "NOT_CHARGED", current.attempts()), now), now),
                    ReconcileTransition.FAILED);
            case PENDING, TRANSIENT, REJECTED -> ReconcileTransition.STILL_PENDING;
        };
    }

    private boolean trySettleSucceeded(Invoice invoice, Payment updated, Instant paidAt, Instant now) {
        if (!payments.transitionFromPending(updated)) {
            return false;
        }
        if (!invoices.updateStatusIfOpen(invoice.id(), InvoiceStatus.PAID, paidAt)) {
            throw BillingException.conflict("CONCURRENT_MODIFICATION", invoice.id());
        }
        journal.recordInvoicePaid(invoice, updated, paidAt, now);
        return true;
    }

    private boolean trySettleFailed(Payment updated, Instant now) {
        if (!payments.transitionFromPending(updated)) {
            return false;
        }
        journal.recordPaymentFailed(updated, now);
        return true;
    }

    private PaymentWriteResult insertOrReload(Invoice invoice, String idempotencyKey) {
        Payment candidate = PaymentPolicy.createPending(journal.nextId(), invoice, idempotencyKey, clock.instant());
        if (!payments.insertIfAbsent(candidate)) {
            Payment raced = payments.findByIdempotencyKey(invoice.id(), idempotencyKey)
                    .orElseThrow(() -> BillingException.conflict("IDEMPOTENCY_CONFLICT", idempotencyKey));
            return new PaymentWriteResult(raced, true);
        }
        return new PaymentWriteResult(candidate, false);
    }

    private LockedPair<Invoice, Payment> lockForPayment(Payment payment) {
        return SettlementSupport.lockPair(
                invoices.findByIdForUpdate(payment.invoiceId()), payment.invoiceId(),
                payments.findById(payment.id()), payment.id());
    }

    private Payment returnIfApplied(boolean applied, Payment updated) {
        return SettlementSupport.appliedOrReload(applied, updated, payments::findById, updated.id());
    }
}

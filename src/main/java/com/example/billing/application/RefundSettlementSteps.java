package com.example.billing.application;

import com.example.billing.domain.Money;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentPolicy;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundDraft;
import com.example.billing.domain.RefundPolicy;
import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional persistence steps for refund initiation and settlement.
 */
public class RefundSettlementSteps {

    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final SettlementJournal journal;
    private final Clock clock;

    public RefundSettlementSteps(
            PaymentRepository payments,
            RefundRepository refunds,
            SettlementJournal journal,
            Clock clock
    ) {
        this.payments = payments;
        this.refunds = refunds;
        this.journal = journal;
        this.clock = clock;
    }

    @Transactional
    public RefundInitiation initiateRefund(String paymentId, String idempotencyKey, Money amount) {
        Payment payment = SettlementSupport.requireFound(payments.findByIdForUpdate(paymentId), paymentId);
        Optional<Refund> existing = refunds.findByIdempotencyKey(payment.id(), idempotencyKey);
        if (existing.isPresent()) {
            return verifyReplay(existing.get(), payment.chargeId(), amount);
        }
        ensureRefundableBalance(payment, amount);
        return insertOrReload(payment, idempotencyKey, amount);
    }

    @Transactional
    public Refund recordRefundOutcome(Refund pending, GatewayRefundOutcome outcome) {
        Payment payment = SettlementSupport.requireFound(
                payments.findByIdForUpdate(pending.paymentId()), pending.paymentId());
        Refund current = SettlementSupport.requireFound(refunds.findById(pending.id()), pending.id());
        return applyRefundOutcome(payment, current, outcome);
    }

    @Transactional
    public ReconcileTransition reconcileRefundOutcome(Refund target, GatewayRefundOutcome outcome) {
        Payment payment = SettlementSupport.requireFound(
                payments.findByIdForUpdate(target.paymentId()), target.paymentId());
        Refund current = SettlementSupport.requireFound(refunds.findById(target.id()), target.id());
        return applyReconcileOutcome(payment, current, outcome);
    }

    private Refund applyRefundOutcome(Payment payment, Refund current, GatewayRefundOutcome outcome) {
        Instant now = clock.instant();
        return switch (outcome.kind()) {
            case SUCCEEDED -> {
                Refund updated = RefundPolicy.markSucceeded(current, outcome.refundId(), now);
                yield returnIfApplied(trySettleSucceeded(payment, updated, now), updated);
            }
            case FAILED -> {
                Refund updated = RefundPolicy.markFailed(current, outcome.refundId(), "FAILED", now);
                yield returnIfApplied(refunds.transitionFromPending(updated), updated);
            }
            case REJECTED -> {
                String reason = PaymentPolicy.gatewayRejectedReason(outcome.httpStatus());
                Refund updated = RefundPolicy.markFailed(current, null, reason, now);
                yield returnIfApplied(refunds.transitionFromPending(updated), updated);
            }
            case TRANSIENT, NOT_FOUND -> current;
        };
    }

    private ReconcileTransition applyReconcileOutcome(
            Payment payment, Refund current, GatewayRefundOutcome outcome) {
        Instant now = clock.instant();
        return switch (outcome.kind()) {
            case SUCCEEDED -> ReconcileTransition.fromApplied(
                    trySettleSucceeded(payment, RefundPolicy.markSucceeded(current, outcome.refundId(), now), now),
                    ReconcileTransition.SUCCEEDED);
            case FAILED -> ReconcileTransition.fromApplied(
                    refunds.transitionFromPending(RefundPolicy.markFailed(current, outcome.refundId(), "FAILED", now)),
                    ReconcileTransition.FAILED);
            case NOT_FOUND -> ReconcileTransition.fromApplied(
                    refunds.transitionFromPending(RefundPolicy.markFailed(current, null, "NOT_REFUNDED", now)),
                    ReconcileTransition.FAILED);
            case TRANSIENT, REJECTED -> ReconcileTransition.STILL_PENDING;
        };
    }

    private boolean trySettleSucceeded(Payment payment, Refund updatedRefund, Instant now) {
        if (!refunds.transitionFromPending(updatedRefund)) {
            return false;
        }
        Payment updatedPayment = PaymentPolicy.applyRefund(payment, updatedRefund.amount(), now);
        payments.updateRefundProgress(updatedPayment);
        journal.recordPaymentRefunded(updatedPayment, updatedRefund, now);
        return true;
    }

    private void ensureRefundableBalance(Payment payment, Money amount) {
        if (!PaymentPolicy.isRefundable(payment.status())) {
            throw BillingException.unprocessable("PAYMENT_NOT_REFUNDABLE", payment.status().name());
        }
        Money remaining = PaymentPolicy.refundableBalance(payment, refunds.sumPendingAmountByPaymentId(payment.id()));
        if (amount.compareTo(remaining) > 0) {
            throw BillingException.unprocessable("REFUND_EXCEEDS_PAYMENT", remaining.toString());
        }
    }

    private RefundInitiation insertOrReload(Payment payment, String idempotencyKey, Money amount) {
        RefundDraft draft = new RefundDraft(journal.nextId(), payment.id(), idempotencyKey, amount, clock.instant());
        Refund candidate = RefundPolicy.createPending(draft);
        if (!refunds.insertIfAbsent(candidate)) {
            Refund raced = refunds.findByIdempotencyKey(payment.id(), idempotencyKey)
                    .orElseThrow(() -> BillingException.conflict("IDEMPOTENCY_CONFLICT", idempotencyKey));
            return verifyReplay(raced, payment.chargeId(), amount);
        }
        return new RefundInitiation(candidate, payment.chargeId(), false);
    }

    private static RefundInitiation verifyReplay(Refund existing, String chargeId, Money amount) {
        if (!existing.amount().equals(amount)) {
            throw BillingException.conflict("IDEMPOTENCY_CONFLICT", existing.idempotencyKey());
        }
        return new RefundInitiation(existing, chargeId, true);
    }

    private Refund returnIfApplied(boolean applied, Refund updated) {
        return SettlementSupport.appliedOrReload(applied, updated, refunds::findById, updated.id());
    }
}

package com.example.billing.application;

import com.example.billing.domain.Money;
import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Short transactional persistence steps for partial and full payment refunds.
 */
public class RefundTxWriter {

    private static final String ENTITY_PAYMENT = "PAYMENT";

    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final OutboxEventRepository outbox;
    private final AuditService audit;
    private final IdGenerator ids;
    private final Clock clock;

    public record RefundReservation(Refund refund, boolean replayed, String chargeId) {
    }

    private record LockedRefund(Refund refund, Payment payment) {
    }

    public RefundTxWriter(
            PaymentRepository payments,
            RefundRepository refunds,
            OutboxEventRepository outbox,
            AuditService audit,
            IdGenerator ids,
            Clock clock
    ) {
        this.payments = payments;
        this.refunds = refunds;
        this.outbox = outbox;
        this.audit = audit;
        this.ids = ids;
        this.clock = clock;
    }

    @Transactional
    public RefundReservation reserveOrReplay(CreateRefundCommand cmd) {
        Payment payment = payments.findByIdForUpdate(cmd.paymentId())
                .orElseThrow(() -> BillingException.notFound(cmd.paymentId()));
        Optional<Refund> existing = refunds.findByPaymentAndKey(payment.id(), cmd.idempotencyKey());
        if (existing.isPresent()) {
            return verifyReplay(existing.get(), cmd.amount(), payment.chargeId());
        }
        ensureRefundableWithinBalance(payment, cmd.amount());
        Refund candidate = new Refund(ids.nextId(), payment.id(), cmd.idempotencyKey(), cmd.amount(), clock.instant());
        if (!refunds.insertIfAbsent(candidate)) {
            Refund raced = refunds.findByPaymentAndKey(payment.id(), cmd.idempotencyKey()).orElseThrow();
            return verifyReplay(raced, cmd.amount(), payment.chargeId());
        }
        return new RefundReservation(candidate, false, payment.chargeId());
    }

    private static RefundReservation verifyReplay(Refund existing, Money amount, String chargeId) {
        if (!existing.amount().equals(amount)) {
            throw BillingException.conflict("IDEMPOTENCY_CONFLICT", existing.idempotencyKey());
        }
        return new RefundReservation(existing, true, chargeId);
    }

    private void ensureRefundableWithinBalance(Payment payment, Money amount) {
        if (!payment.status().isRefundable()) {
            throw BillingException.unprocessable("PAYMENT_NOT_REFUNDABLE", payment.status().name());
        }
        Money pendingSum = refunds.sumPendingAmountByPayment(payment.id());
        Money remaining = payment.amount().subtract(payment.refundedAmount()).subtract(pendingSum);
        if (amount.compareTo(remaining) > 0) {
            throw BillingException.unprocessable("REFUND_EXCEEDS_PAYMENT", remaining.toString());
        }
    }

    public List<Refund> findStuckPending(Instant cutoff, int limit) {
        return refunds.findStuckPending(cutoff, limit);
    }

    @Transactional
    public Refund applyRefundResult(String refundId, GatewayRefundOutcome outcome) {
        LockedRefund locked = lockRefundAndPayment(refundId);
        return switch (outcome.kind()) {
            case SUCCEEDED -> finishRefundSucceeded(locked.refund(), locked.payment(), outcome.refundId());
            case FAILED, REJECTED -> finishRefundFailed(locked.refund(), outcome.refundId(), outcome.failureReason());
            case TRANSIENT_ERROR -> locked.refund();
        };
    }

    @Transactional
    public boolean settleFromReconcile(String refundId, GatewayRefundStatusOutcome outcome) {
        LockedRefund locked = lockRefundAndPayment(refundId);
        return switch (outcome.kind()) {
            case SUCCEEDED -> trySettleSucceeded(locked.refund(), locked.payment(), outcome.refundId());
            case FAILED -> trySettleFailed(locked.refund(), outcome.refundId(), "FAILED");
            case NOT_FOUND -> trySettleFailed(locked.refund(), null, "NOT_REFUNDED");
            case TRANSIENT_ERROR -> false;
        };
    }

    private LockedRefund lockRefundAndPayment(String refundId) {
        Refund initial = refunds.findById(refundId).orElseThrow();
        Payment lockedPayment = payments.findByIdForUpdate(initial.paymentId()).orElseThrow();
        return new LockedRefund(refunds.findById(refundId).orElseThrow(), lockedPayment);
    }

    private Refund finishRefundSucceeded(Refund current, Payment lockedPayment, String gatewayRefundId) {
        trySettleSucceeded(current, lockedPayment, gatewayRefundId);
        return refunds.findById(current.id()).orElseThrow();
    }

    private Refund finishRefundFailed(Refund current, String gatewayRefundId, String reason) {
        trySettleFailed(current, gatewayRefundId, reason);
        return refunds.findById(current.id()).orElseThrow();
    }

    private boolean trySettleSucceeded(Refund current, Payment lockedPayment, String gatewayRefundId) {
        Instant now = clock.instant();
        Refund succeeded = current.markSucceeded(gatewayRefundId, now);
        if (!refunds.resolveFromPending(succeeded)) {
            return false;
        }
        Payment updatedPayment = lockedPayment.applyRefund(succeeded.amount(), now);
        payments.updateRefunded(updatedPayment);
        outbox.insert(OutboxPayloads.paymentRefundedEvent(ids.nextId(), updatedPayment, succeeded, now));
        audit.append(ENTITY_PAYMENT, updatedPayment.id(), "PAYMENT_REFUNDED",
                "refundId=" + succeeded.id() + ",amount=" + succeeded.amount()
                        + ",refundedTotal=" + updatedPayment.refundedAmount());
        return true;
    }

    private boolean trySettleFailed(Refund current, String gatewayRefundId, String reason) {
        Refund failed = current.markFailed(gatewayRefundId, reason, clock.instant());
        return refunds.resolveFromPending(failed);
    }
}

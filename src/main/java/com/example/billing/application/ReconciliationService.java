package com.example.billing.application;

import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;

/**
 * Reconciles stuck PENDING payments and refunds against the gateway outside DB transactions.
 */
public class ReconciliationService {

    private static final int BATCH_LIMIT = 100;

    private final ReconciliationTargets targets;
    private final GatewayOperationRunner gatewayRunner;
    private final Duration stuckAfter;
    private final Clock clock;

    public ReconciliationService(
            ReconciliationTargets targets,
            GatewayOperationRunner gatewayRunner,
            Duration stuckAfter,
            Clock clock
    ) {
        this.targets = targets;
        this.gatewayRunner = gatewayRunner;
        this.stuckAfter = stuckAfter;
        this.clock = clock;
    }

    public ReconciliationResult reconcile() {
        Instant cutoff = clock.instant().minus(stuckAfter);
        Map<ReconcileTransition, Integer> counts = new EnumMap<>(ReconcileTransition.class);
        int checked = 0;
        for (Payment payment : targets.payments().findStuckPending(cutoff, BATCH_LIMIT)) {
            counts.merge(reconcilePayment(payment), 1, Integer::sum);
            checked++;
        }
        for (Refund refund : targets.refunds().findStuckPending(cutoff, BATCH_LIMIT)) {
            counts.merge(reconcileRefund(refund), 1, Integer::sum);
            checked++;
        }
        return new ReconciliationResult(
                checked,
                counts.getOrDefault(ReconcileTransition.SUCCEEDED, 0),
                counts.getOrDefault(ReconcileTransition.FAILED, 0),
                counts.getOrDefault(ReconcileTransition.STILL_PENDING, 0));
    }

    private ReconcileTransition reconcilePayment(Payment payment) {
        GatewayChargeOutcome outcome = gatewayRunner.fetchChargeStatus(payment.id());
        if (outcome.kind() == GatewayChargeOutcome.Kind.PENDING || outcome.isTransient()) {
            return ReconcileTransition.STILL_PENDING;
        }
        return targets.paymentSteps().reconcileChargeOutcome(payment, outcome);
    }

    private ReconcileTransition reconcileRefund(Refund refund) {
        GatewayRefundOutcome outcome = gatewayRunner.fetchRefundStatus(refund.id());
        if (outcome.isTransient()) {
            return ReconcileTransition.STILL_PENDING;
        }
        return targets.refundSteps().reconcileRefundOutcome(refund, outcome);
    }
}

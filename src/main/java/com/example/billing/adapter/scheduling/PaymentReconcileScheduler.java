package com.example.billing.adapter.scheduling;

import com.example.billing.application.ReconcileService;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Periodic background trigger for stuck payment and refund reconciliation.
 */
public class PaymentReconcileScheduler {

    private final ReconcileService reconcileService;

    public PaymentReconcileScheduler(ReconcileService reconcileService) {
        this.reconcileService = reconcileService;
    }

    @Scheduled(
            fixedDelayString = "${billing.payments.reconcile-interval}",
            initialDelayString = "${billing.payments.reconcile-interval}"
    )
    public void runScheduledReconciliation() {
        reconcileService.reconcile();
    }
}

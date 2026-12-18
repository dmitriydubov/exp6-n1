package com.example.billing.adapter.scheduling;

import com.example.billing.application.ReconciliationService;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Periodically triggers reconciliation of stuck pending payments and refunds.
 */
public class ReconciliationScheduler {

    private final ReconciliationService reconciliation;

    public ReconciliationScheduler(ReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @Scheduled(
            fixedDelayString = "${billing.payments.reconcile-interval}",
            initialDelayString = "${billing.payments.reconcile-interval}"
    )
    public void runReconciliation() {
        reconciliation.reconcile();
    }
}

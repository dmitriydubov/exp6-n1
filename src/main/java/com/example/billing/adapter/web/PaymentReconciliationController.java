package com.example.billing.adapter.web;

import com.example.billing.adapter.web.PaymentViews.ReconciliationView;
import com.example.billing.application.ReconciliationService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoint for on-demand reconciliation of stuck payments and refunds.
 */
@RestController
public class PaymentReconciliationController {

    private final ReconciliationService reconciliation;

    public PaymentReconciliationController(ReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @PostMapping("/api/payments/reconcile")
    public ReconciliationView reconcile() {
        return PaymentViewMapper.toReconciliationView(reconciliation.reconcile());
    }
}

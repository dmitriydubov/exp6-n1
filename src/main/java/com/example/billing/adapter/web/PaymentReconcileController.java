package com.example.billing.adapter.web;

import com.example.billing.application.ReconcileService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoint for on-demand stuck payment and refund reconciliation.
 */
@RestController
public class PaymentReconcileController {

    private final ReconcileService reconcileService;

    public PaymentReconcileController(ReconcileService reconcileService) {
        this.reconcileService = reconcileService;
    }

    @PostMapping("/api/payments/reconcile")
    public ReconcileView reconcile() {
        return PaymentViewMapper.toReconcileView(reconcileService.reconcile());
    }
}

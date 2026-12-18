package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;

/**
 * Shared guard ensuring an invoice is OPEN and has no PENDING payment in progress.
 */
final class InvoicePaymentGuard {

    private InvoicePaymentGuard() {
    }

    static void ensureOpenAndIdle(Invoice invoice, PaymentRepository payments) {
        if (invoice.status() != InvoiceStatus.OPEN) {
            throw BillingException.unprocessable("INVOICE_NOT_OPEN", invoice.status().name());
        }
        payments.findPendingByInvoiceId(invoice.id()).ifPresent(pending -> {
            throw BillingException.conflict("PAYMENT_IN_PROGRESS", pending.id());
        });
    }
}

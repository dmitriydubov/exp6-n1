package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.billing.domain.Account;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentFailure;
import com.example.billing.domain.PaymentPolicy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class InvoicePaymentGuardTest {

    @Test
    @DisplayName("AC-13: blocks manual pay and void while a PENDING payment exists, allows after FAILED")
    @Tag("risk-state")
    @Tag("risk-contract")
    @Tag("risk-race")
    void blocksManualPayAndVoidWhenPaymentPending() {
        BillingTestFixture fx = new BillingTestFixture();
        fx.planService.create(new CreatePlanCommand("PAY_M", "Pay Monthly", "GROWTH", "MONTHLY", "60.25", 100L, "0.10"));
        Account account = fx.accountService.create(new CreateAccountCommand("org-g1", "Guard Org"));
        Invoice inv = fx.subscriptionService.create(
                new CreateSubscriptionCommand(account.id(), "PAY_M", 2, "2027-03-01")).initialInvoice();

        Payment pending = PaymentPolicy.createPending("pay-pend-1", inv, "k1", fx.clock.instant());
        fx.payments.insertIfAbsent(pending);

        BillingException payErr = assertThrows(BillingException.class, () -> fx.invoiceService.pay(inv.id()));
        assertEquals(BillingException.Kind.CONFLICT, payErr.kind());
        assertEquals("PAYMENT_IN_PROGRESS", payErr.code());
        assertEquals("pay-pend-1", payErr.detail());

        BillingException voidErr = assertThrows(BillingException.class, () -> fx.invoiceService.voidInvoice(inv.id()));
        assertEquals(BillingException.Kind.CONFLICT, voidErr.kind());
        assertEquals("PAYMENT_IN_PROGRESS", voidErr.code());
        assertEquals("pay-pend-1", voidErr.detail());
        assertEquals(InvoiceStatus.OPEN, fx.invoiceService.getById(inv.id()).status());

        Payment failed = PaymentPolicy.markFailed(pending, new PaymentFailure("ch_1", "DECLINED:x", 1), fx.clock.instant());
        fx.payments.transitionFromPending(failed);

        fx.setForceInvoiceStatusConflict(true);
        BillingException racePay = assertThrows(BillingException.class, () -> fx.invoiceService.pay(inv.id()));
        assertEquals("CONCURRENT_MODIFICATION", racePay.code());
        fx.setForceInvoiceStatusConflict(false);

        Invoice paid = fx.invoiceService.pay(inv.id());
        assertEquals(InvoiceStatus.PAID, paid.status());
        assertEquals(fx.clock.instant(), paid.paidAt());
        assertEquals("missing", assertThrows(BillingException.class, () -> fx.invoiceService.pay("missing")).detail());
    }
}

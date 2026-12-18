package com.example.billing.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class PaymentPolicyTest {

    private static final Instant T0 = Instant.parse("2027-03-10T12:00:00Z");
    private static final Instant T1 = Instant.parse("2027-03-10T12:01:00Z");

    @Test
    @DisplayName("AC-4, AC-5, AC-23: transitions payment and refund states and computes refundable balance")
    @Tag("risk-money")
    @Tag("risk-state")
    void transitionsPaymentAndRefundStates() {
        Invoice invoice = new Invoice("inv-1", "sub-1", "acc-1", InvoiceKind.RECURRING,
                LocalDate.of(2027, 3, 1), LocalDate.of(2027, 4, 1), List.of(),
                Money.parse("120.50"), Money.parse("120.50"), InvoiceStatus.OPEN, T0, null);
        Payment pending = PaymentPolicy.createPending("pay-1", invoice, "idem-1", T0);
        assertEquals(PaymentStatus.PENDING, pending.status());
        assertEquals(Money.ZERO, pending.refundedAmount());
        assertEquals(0, pending.attempts());
        assertNull(pending.chargeId());

        Payment progressed = PaymentPolicy.withPendingProgress(pending, "ch_2", 1, T1);
        assertEquals(PaymentStatus.PENDING, progressed.status());
        assertEquals("ch_2", progressed.chargeId());
        assertEquals(1, progressed.attempts());
        assertEquals(T1, progressed.updatedAt());

        Payment failed = PaymentPolicy.markFailed(pending, new PaymentFailure("ch_3", "DECLINED:insufficient_funds", 1), T1);
        assertEquals(PaymentStatus.FAILED, failed.status());
        assertEquals("ch_3", failed.chargeId());
        assertEquals("DECLINED:insufficient_funds", failed.failureReason());
        assertEquals(1, failed.attempts());

        Payment succeeded = PaymentPolicy.markSucceeded(pending, "ch_1", 2, T1);
        assertEquals(PaymentStatus.SUCCEEDED, succeeded.status());
        assertEquals("ch_1", succeeded.chargeId());
        assertEquals(2, succeeded.attempts());
        assertTrue(PaymentPolicy.isRefundable(succeeded.status()));

        Payment partial = PaymentPolicy.applyRefund(succeeded, Money.parse("30.00"), T1);
        assertEquals(PaymentStatus.PARTIALLY_REFUNDED, partial.status());
        assertEquals(Money.parse("30.00"), partial.refundedAmount());
        assertEquals(Money.parse("40.50"), PaymentPolicy.refundableBalance(partial, Money.parse("50.00")));
        assertTrue(PaymentPolicy.isRefundable(partial.status()));

        Payment full = PaymentPolicy.applyRefund(partial, Money.parse("90.50"), T1);
        assertEquals(PaymentStatus.REFUNDED, full.status());
        assertEquals(Money.parse("120.50"), full.refundedAmount());
        assertFalse(PaymentPolicy.isRefundable(PaymentStatus.PENDING));
        assertFalse(PaymentPolicy.isRefundable(PaymentStatus.FAILED));
        assertFalse(PaymentPolicy.isRefundable(PaymentStatus.REFUNDED));
        assertEquals("DECLINED:card_declined", PaymentPolicy.declinedReason("card_declined"));
        assertEquals("DECLINED:", PaymentPolicy.declinedReason(null));
        assertEquals("GATEWAY_REJECTED:422", PaymentPolicy.gatewayRejectedReason(422));
    }

    @Test
    @DisplayName("AC-23, AC-24: transitions refund states between PENDING, SUCCEEDED, and FAILED")
    @Tag("risk-state")
    void transitionsRefundStates() {
        Refund pending = RefundPolicy.createPending(
                new RefundDraft("ref-1", "pay-1", "idem-r1", Money.parse("30.00"), T0));
        assertEquals(RefundStatus.PENDING, pending.status());
        assertNull(pending.gatewayRefundId());
        assertNull(pending.failureReason());
        assertEquals(T0, pending.createdAt());

        Refund succeeded = RefundPolicy.markSucceeded(pending, "re_1", T1);
        assertEquals(RefundStatus.SUCCEEDED, succeeded.status());
        assertEquals("re_1", succeeded.gatewayRefundId());
        assertNull(succeeded.failureReason());
        assertEquals(T1, succeeded.updatedAt());

        Refund failed = RefundPolicy.markFailed(pending, "re_2", "FAILED", T1);
        assertEquals(RefundStatus.FAILED, failed.status());
        assertEquals("re_2", failed.gatewayRefundId());
        assertEquals("FAILED", failed.failureReason());
        assertEquals(T1, failed.updatedAt());
    }
}

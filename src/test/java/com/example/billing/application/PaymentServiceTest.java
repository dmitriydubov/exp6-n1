package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentPolicy;
import com.example.billing.domain.PaymentStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class PaymentServiceTest {

    @Test
    @DisplayName("AC-1, AC-10, AC-39: pays invoice, emits outbox/audit using Clock, and replays idempotently")
    @Tag("risk-replay")
    @Tag("risk-time")
    void paysInvoiceAndReplaysIdempotently() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.createSampleInvoice();
        Instant t0 = fx.base.clock.instant();

        PaymentWriteResult created = fx.paymentService.createPayment(new CreatePaymentCommand(invoice.id(), "pay-1"));
        assertFalse(created.replayed());
        Payment p = created.payment();
        assertEquals(PaymentStatus.SUCCEEDED, p.status());
        assertEquals(Money.parse("120.50"), p.amount());
        assertEquals(Money.ZERO, p.refundedAmount());
        assertEquals("ch_1", p.chargeId());
        assertNull(p.failureReason());
        assertEquals(1, p.attempts());
        assertEquals(t0, p.createdAt());
        assertEquals(t0, p.updatedAt());
        assertEquals(1, fx.gateway.chargeCalls.size());

        Invoice paid = fx.base.invoiceService.getById(invoice.id());
        assertEquals(InvoiceStatus.PAID, paid.status());
        assertEquals(t0, paid.paidAt());

        List<OutboxEvent> events = fx.outbox.all();
        assertEquals(1, events.size());
        assertEquals("INVOICE", events.get(0).aggregateType());
        assertEquals(invoice.id(), events.get(0).aggregateId());
        assertEquals("INVOICE_PAID", events.get(0).eventType());
        JsonNode payload = fx.json.readTree(events.get(0).payload());
        assertEquals(p.id(), payload.get("paymentId").asString());
        assertEquals("120.50", payload.get("amount").asString());
        assertEquals(t0.toString(), payload.get("paidAt").asString());
        assertEquals("PAYMENT_SUCCEEDED", fx.base.auditService.listByEntity("PAYMENT", p.id()).get(0).eventType());
        assertEquals("INVOICE_PAID", fx.base.auditService.listByEntity("INVOICE", invoice.id()).get(1).eventType());

        PaymentWriteResult replay = fx.paymentService.createPayment(new CreatePaymentCommand(invoice.id(), " pay-1 "));
        assertTrue(replay.replayed());
        assertEquals(p.id(), replay.payment().id());
        assertEquals(1, fx.gateway.chargeCalls.size());
        assertEquals(1, fx.outbox.all().size());
        assertEquals(1, fx.paymentService.listByInvoice(invoice.id()).size());
        assertEquals(p.id(), fx.paymentService.getById(p.id()).id());
    }

    @Test
    @DisplayName("AC-4, AC-5, AC-7: handles DECLINED, 400/409/422 rejection, and exhausted retries")
    void handlesDeclinedRejectedAndExhaustedRetries() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.createSampleInvoice();

        fx.gateway.enqueueCharge(GatewayChargeOutcome.declined("ch_3", "insufficient_funds"));
        Payment dec1 = fx.paymentService.createPayment(new CreatePaymentCommand(invoice.id(), "p-dec1")).payment();
        assertEquals(PaymentStatus.FAILED, dec1.status());
        assertEquals("DECLINED:insufficient_funds", dec1.failureReason());
        assertEquals("ch_3", dec1.chargeId());
        assertEquals(1, dec1.attempts());
        assertEquals(InvoiceStatus.OPEN, fx.base.invoiceService.getById(invoice.id()).status());
        assertEquals("PAYMENT_FAILED", fx.outbox.all().get(0).eventType());
        assertTrue(fx.base.auditService.listByEntity("PAYMENT", dec1.id()).isEmpty());

        fx.gateway.enqueueCharge(GatewayChargeOutcome.declined("ch_4", null));
        Payment decNull = fx.paymentService.createPayment(new CreatePaymentCommand(invoice.id(), "p-dec2")).payment();
        assertEquals("DECLINED:", decNull.failureReason());

        for (int code : new int[] {400, 409, 422}) {
            int callsBefore = fx.gateway.chargeCalls.size();
            fx.gateway.enqueueCharge(GatewayChargeOutcome.rejected(code));
            Payment rej = fx.paymentService.createPayment(
                    new CreatePaymentCommand(invoice.id(), "p-rej-" + code)).payment();
            assertEquals(PaymentStatus.FAILED, rej.status());
            assertEquals("GATEWAY_REJECTED:" + code, rej.failureReason());
            assertNull(rej.chargeId());
            assertEquals(1, rej.attempts());
            assertEquals(callsBefore + 1, fx.gateway.chargeCalls.size());
        }

        fx.gateway.enqueueCharge(GatewayChargeOutcome.transientFailure(),
                GatewayChargeOutcome.transientFailure(), GatewayChargeOutcome.transientFailure());
        Payment pending = fx.paymentService.createPayment(new CreatePaymentCommand(invoice.id(), "p-retry")).payment();
        assertEquals(PaymentStatus.PENDING, pending.status());
        assertNull(pending.chargeId());
        assertEquals(3, pending.attempts());
        assertEquals(2, fx.recordedSleeps.size());
    }

    @Test
    @DisplayName("AC-11, AC-12: enforces validation, not-found, status, and payment-in-progress order")
    @Tag("risk-storage")
    @Tag("risk-state")
    void enforcesValidationAndPreconditionOrder() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.createSampleInvoice();

        assertError(() -> fx.paymentService.createPayment(new CreatePaymentCommand("bad id", null)),
                BillingException.Kind.INVALID, "VALIDATION", "invoiceId");
        for (String badKey : new String[] {null, "", "   ", "k".repeat(65), "bad key"}) {
            assertError(() -> fx.paymentService.createPayment(new CreatePaymentCommand("unknown", badKey)),
                    BillingException.Kind.INVALID, "VALIDATION", "idempotencyKey");
        }
        assertError(() -> fx.paymentService.createPayment(new CreatePaymentCommand("unknown-inv", "k".repeat(64))),
                BillingException.Kind.NOT_FOUND, "NOT_FOUND", "unknown-inv");
        assertError(() -> fx.paymentService.getById("bad id"),
                BillingException.Kind.INVALID, "VALIDATION", "paymentId");
        assertError(() -> fx.paymentService.getById("missing-p"),
                BillingException.Kind.NOT_FOUND, "NOT_FOUND", "missing-p");
        assertError(() -> fx.paymentService.listByInvoice("missing-i"),
                BillingException.Kind.NOT_FOUND, "NOT_FOUND", "missing-i");

        fx.gateway.enqueueCharge(GatewayChargeOutcome.pending("ch_p"));
        Payment pend = fx.paymentService.createPayment(new CreatePaymentCommand(invoice.id(), "k".repeat(64))).payment();
        assertError(() -> fx.paymentService.createPayment(new CreatePaymentCommand(invoice.id(), "other-key")),
                BillingException.Kind.CONFLICT, "PAYMENT_IN_PROGRESS", pend.id());

        Invoice inv2 = fx.base.invoiceService.voidInvoice(fx.base.subscriptionService.create(
                new CreateSubscriptionCommand(
                        fx.base.accountService.create(new CreateAccountCommand("org-v", "V")).id(),
                        "PAY_M", 1, "2027-03-01")).initialInvoice().id());
        assertError(() -> fx.paymentService.createPayment(new CreatePaymentCommand(inv2.id(), "k1")),
                BillingException.Kind.UNPROCESSABLE, "INVOICE_NOT_OPEN", "VOID");
        assertEquals(0, fx.gateway.chargeCalls.size() - 1);
    }

    @Test
    @DisplayName("AC-37: conditional PENDING transitions and insert races leave already-closed payments untouched")
    @Tag("risk-race")
    @Tag("risk-replay")
    void handlesConditionalTransitionsAndInsertRaces() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.createSampleInvoice();
        Payment existing = PaymentPolicy.markSucceeded(
                PaymentPolicy.createPending("pay-raced", invoice, "k-race", fx.base.clock.instant()),
                "ch_w", 1, fx.base.clock.instant());
        fx.base.payments.simulateInsertRace(existing);
        PaymentWriteResult raced = fx.paymentService.createPayment(new CreatePaymentCommand(invoice.id(), "k-race"));
        assertTrue(raced.replayed());
        assertEquals("pay-raced", raced.payment().id());
        fx.base.payments.simulateInsertRace(null);
        assertError(() -> fx.paymentService.createPayment(new CreatePaymentCommand(invoice.id(), "k-race-2")),
                BillingException.Kind.CONFLICT, "IDEMPOTENCY_CONFLICT", "k-race-2");
        fx.base.payments.clearInsertRace();

        Payment pending = fx.paymentSteps.initiatePayment(invoice.id(), "k-cond").payment();
        fx.base.payments.setForceTransitionAlreadyClosed(true);
        Payment afterSuccess = fx.paymentSteps.recordChargeOutcome(
                pending, GatewayChargeOutcome.succeeded("ch_9"), 1);
        assertEquals(PaymentStatus.PENDING, afterSuccess.status());
        assertNull(afterSuccess.chargeId());
        assertEquals(InvoiceStatus.OPEN, fx.base.invoiceService.getById(invoice.id()).status());
        assertTrue(fx.outbox.all().isEmpty());
        Payment afterDeclined = fx.paymentSteps.recordChargeOutcome(
                pending, GatewayChargeOutcome.declined("ch_9", "x"), 1);
        assertEquals(PaymentStatus.PENDING, afterDeclined.status());
        Payment afterPending = fx.paymentSteps.recordChargeOutcome(
                pending, GatewayChargeOutcome.pending("ch_9"), 1);
        assertNull(afterPending.chargeId());
        assertTrue(fx.outbox.all().isEmpty());

        fx.base.payments.setForceTransitionAlreadyClosed(false);
        fx.base.setForceInvoiceStatusConflict(true);
        assertError(() -> fx.paymentSteps.recordChargeOutcome(pending, GatewayChargeOutcome.succeeded("ch_9"), 1),
                BillingException.Kind.CONFLICT, "CONCURRENT_MODIFICATION", invoice.id());
    }

    private static void assertError(Runnable call, BillingException.Kind kind, String code, String detail) {
        BillingException ex = assertThrows(BillingException.class, call::run);
        assertEquals(kind, ex.kind());
        assertEquals(code, ex.code());
        assertEquals(detail, ex.detail());
    }
}

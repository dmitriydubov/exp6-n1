package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.AuditEvent;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import com.example.billing.domain.WebhookEventType;
import com.example.billing.domain.WebhookOutcomeKind;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class PaymentServiceUnitTest {

    private static final Instant T0 = Instant.parse("2027-03-10T12:00:00Z");

    @Test
    @DisplayName("AC-1, AC-10, AC-39: успешный платёж, outbox, аудит, повтор и время из Clock")
    @Tag("risk-replay")
    @Tag("risk-time")
    void createsSucceededPaymentRecordsOutboxAuditAndReplaysIdempotently() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.seedStandardInvoice();

        PaymentWriteResult created = fx.paymentService.createPayment(invoice.id(), "pay-1");
        assertFalse(created.replayed());
        Payment p = created.payment();
        assertEquals(PaymentStatus.SUCCEEDED, p.status());
        assertEquals("120.50", p.amount().toString());
        assertEquals("0.00", p.refundedAmount().toString());
        assertEquals("ch_1", p.chargeId());
        assertNull(p.failureReason());
        assertEquals(1, p.attempts());
        assertEquals(T0, p.createdAt());
        assertEquals(T0, p.updatedAt());
        assertEquals(1, fx.chargeCalls.size());

        Invoice settled = fx.base.invoiceService.getById(invoice.id());
        assertEquals(InvoiceStatus.PAID, settled.status());
        assertEquals(T0, settled.paidAt());

        List<OutboxEvent> outbox = fx.ports.allOutboxEvents();
        assertEquals(1, outbox.size());
        assertEquals("INVOICE", outbox.get(0).aggregateType());
        assertEquals(invoice.id(), outbox.get(0).aggregateId());
        assertEquals("INVOICE_PAID", outbox.get(0).eventType());
        assertEquals(T0, outbox.get(0).createdAt());
        assertNull(outbox.get(0).publishedAt());

        List<AuditEvent> payAudit = fx.base.auditService.listByEntity("PAYMENT", p.id());
        assertEquals(1, payAudit.size());
        assertEquals("PAYMENT_SUCCEEDED", payAudit.get(0).eventType());
        assertEquals("invoiceId=" + invoice.id() + ",amount=120.50,chargeId=ch_1", payAudit.get(0).payload());
        List<AuditEvent> invAudit = fx.base.auditService.listByEntity("INVOICE", invoice.id());
        assertEquals("INVOICE_PAID", invAudit.get(1).eventType());
        assertEquals("total=120.50", invAudit.get(1).payload());

        fx.base.setNow(T0.plusSeconds(60));
        PaymentWriteResult replay = fx.paymentService.createPayment(invoice.id(), " pay-1 ");
        assertTrue(replay.replayed());
        assertEquals(p.id(), replay.payment().id());
        assertEquals(1, fx.chargeCalls.size());
        assertEquals(1, fx.ports.allOutboxEvents().size());

        Invoice invRace = fx.seedStandardInvoiceForNewOrg("org-ins-race");
        Payment winner = new Payment("won-pay", invRace.id(), invRace.accountId(), "k-race", invRace.total(), T0)
                .withPendingAttempt("ch_0", 1, T0)
                .markFailed("ch_f", "DECLINED:", 1, T0);
        fx.ports.simulatePaymentInsertRace(winner);
        PaymentWriteResult raced = fx.paymentService.createPayment(invRace.id(), "k-race");
        assertTrue(raced.replayed());
        assertEquals("won-pay", raced.payment().id());
        assertEquals(1, fx.paymentService.listByInvoice(invRace.id()).size());
    }

    @Test
    @DisplayName("AC-4, AC-5, AC-7: DECLINED с кодом и без, отказ 400/409/422, исчерпание повторов и max-attempts=1")
    @Tag("risk-infra-errors")
    void handlesDeclinedRejectedAndExhaustedRetries() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.seedStandardInvoice();

        fx.enqueueCharge(
                GatewayChargeOutcome.declined("ch_3", "insufficient_funds"),
                GatewayChargeOutcome.declined("ch_4", null));
        Payment p1 = fx.paymentService.createPayment(invoice.id(), "pay-1").payment();
        assertEquals(PaymentStatus.FAILED, p1.status());
        assertEquals("DECLINED:insufficient_funds", p1.failureReason());
        assertEquals("ch_3", p1.chargeId());
        assertEquals(InvoiceStatus.OPEN, fx.base.invoiceService.getById(invoice.id()).status());
        assertEquals(1, fx.ports.allOutboxEvents().size());
        assertEquals("PAYMENT_FAILED", fx.ports.allOutboxEvents().get(0).eventType());
        assertTrue(fx.ports.allOutboxEvents().get(0).payload().contains("DECLINED:insufficient_funds"));

        Payment p2 = fx.paymentService.createPayment(invoice.id(), "pay-2").payment();
        assertEquals("DECLINED:", p2.failureReason());

        for (int code : List.of(400, 409, 422)) {
            fx.enqueueCharge(GatewayChargeOutcome.rejected(code));
            Payment rej = fx.paymentService.createPayment(invoice.id(), "rej-" + code).payment();
            assertEquals(PaymentStatus.FAILED, rej.status());
            assertEquals("GATEWAY_REJECTED:" + code, rej.failureReason());
            assertEquals(1, rej.attempts());
        }

        fx.enqueueCharge(
                GatewayChargeOutcome.transientError(),
                GatewayChargeOutcome.transientError(),
                GatewayChargeOutcome.transientError());
        Payment pending = fx.paymentService.createPayment(invoice.id(), "pay-pending").payment();
        assertEquals(PaymentStatus.PENDING, pending.status());
        assertNull(pending.chargeId());
        assertNull(pending.failureReason());
        assertEquals(3, pending.attempts());

        PaymentTestFixture singleFx = new PaymentTestFixture();
        Invoice inv2 = singleFx.seedStandardInvoice();
        PaymentService singleAttemptSvc = new PaymentService(
                singleFx.paymentTxWriter, singleFx.gateway,
                new GatewayRetryRunner(new GatewayRetryPolicy(1, Duration.ofMillis(100)), singleFx.sleeper),
                singleFx.base.invoices, singleFx.ports.payments);
        singleFx.enqueueCharge(GatewayChargeOutcome.transientError());
        Payment singlePending = singleAttemptSvc.createPayment(inv2.id(), "single-1").payment();
        assertEquals(PaymentStatus.PENDING, singlePending.status());
        assertEquals(1, singlePending.attempts());
        assertEquals(1, singleFx.chargeCalls.size());
    }

    @Test
    @DisplayName("AC-11, AC-13: порядок проверок платежа и блокировка ручных pay/void при платеже PENDING")
    @Tag("risk-storage")
    @Tag("risk-state")
    @Tag("risk-contract")
    void enforcesPaymentValidationOrderAndManualPayVoidGuards() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice open = fx.seedStandardInvoice();

        assertError("VALIDATION", "invoiceId", () -> fx.paymentService.createPayment("bad id", null));
        for (String badKey : List.of("", "   ", "k".repeat(65), "bad key")) {
            assertError("VALIDATION", "idempotencyKey", () -> fx.paymentService.createPayment("missing-inv", badKey));
        }
        assertError("VALIDATION", "idempotencyKey", () -> fx.paymentService.createPayment("missing-inv", null));
        assertError("NOT_FOUND", "missing-inv", () -> fx.paymentService.createPayment("missing-inv", "k".repeat(64)));
        assertError("NOT_FOUND", "missing-pay", () -> fx.paymentService.getById("missing-pay"));
        assertError("NOT_FOUND", "missing-inv", () -> fx.paymentService.listByInvoice("missing-inv"));

        fx.enqueueCharge(GatewayChargeOutcome.pending("ch_p"));
        Payment pending = fx.paymentService.createPayment(open.id(), "k".repeat(64)).payment();
        assertError("PAYMENT_IN_PROGRESS", pending.id(), () -> fx.paymentService.createPayment(open.id(), "pay-other"));
        assertError("PAYMENT_IN_PROGRESS", pending.id(), () -> fx.base.invoiceService.pay(open.id()));
        assertError("PAYMENT_IN_PROGRESS", pending.id(), () -> fx.base.invoiceService.voidInvoice(open.id()));
        assertEquals(1, fx.chargeCalls.size());

        Invoice second = fx.seedStandardInvoiceForNewOrg("org-b");
        assertEquals(InvoiceStatus.PAID, fx.base.invoiceService.pay(second.id()).status());
        assertTrue(fx.ports.allOutboxEvents().isEmpty());
        assertError("INVOICE_NOT_OPEN", "PAID", () -> fx.paymentService.createPayment(second.id(), "p-on-paid"));

        Invoice third = fx.seedStandardInvoiceForNewOrg("org-c");
        assertEquals(InvoiceStatus.VOID, fx.base.invoiceService.voidInvoice(third.id()).status());
        assertError("INVOICE_NOT_OPEN", "VOID", () -> fx.paymentService.createPayment(third.id(), "p-on-void"));
    }

    private static void assertError(String expectedCode, String expectedDetail, Runnable call) {
        BillingException ex = assertThrows(BillingException.class, call::run);
        assertEquals(expectedCode, ex.code());
        assertEquals(expectedDetail, ex.detail());
    }

    @Test
    @DisplayName("AC-17, AC-18, AC-37: исходы вебхука и условный переход из PENDING без дублей")
    @Tag("risk-replay")
    @Tag("risk-race")
    @Tag("risk-state")
    void processesWebhooksAndSkipsSideEffectsWhenConditionalUpdateLosesRace() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice inv1 = fx.seedStandardInvoice();
        fx.enqueueCharge(GatewayChargeOutcome.pending("ch_init"));
        Payment p1 = fx.paymentService.createPayment(inv1.id(), "pay-1").payment();

        Instant occurred = Instant.parse("2027-03-10T11:59:00Z");
        WebhookResult applied = fx.webhookTxWriter.processEvent(new WebhookCommand(
                "evt_1", WebhookEventType.CHARGE_SUCCEEDED, "ch_9", p1.id(), occurred, null));
        assertEquals(WebhookOutcomeKind.APPLIED, applied.outcome());
        assertEquals(occurred, fx.base.invoiceService.getById(inv1.id()).paidAt());
        assertEquals(WebhookOutcomeKind.DUPLICATE, fx.webhookTxWriter.processEvent(new WebhookCommand(
                "evt_1", WebhookEventType.CHARGE_SUCCEEDED, "ch_9", p1.id(), occurred, null)).outcome());
        assertEquals(WebhookOutcomeKind.UNKNOWN_PAYMENT, fx.webhookTxWriter.processEvent(new WebhookCommand(
                "evt_2", WebhookEventType.CHARGE_SUCCEEDED, "ch_9", "unknown-1", occurred, null)).outcome());
        assertEquals(WebhookOutcomeKind.DUPLICATE, fx.webhookTxWriter.processEvent(new WebhookCommand(
                "evt_2", WebhookEventType.CHARGE_SUCCEEDED, "ch_9", "unknown-1", occurred, null)).outcome());
        assertEquals(WebhookOutcomeKind.ALREADY_FINAL, fx.webhookTxWriter.processEvent(new WebhookCommand(
                "evt_3", WebhookEventType.CHARGE_DECLINED, "ch_9", p1.id(), occurred, "late")).outcome());
        assertEquals(WebhookOutcomeKind.DUPLICATE, fx.webhookTxWriter.processEvent(new WebhookCommand(
                "evt_3", WebhookEventType.CHARGE_DECLINED, "ch_9", p1.id(), occurred, "late")).outcome());

        Invoice inv2 = fx.seedStandardInvoiceForNewOrg("org-race");
        fx.enqueueCharge(GatewayChargeOutcome.pending("ch_init"));
        Payment p2 = fx.paymentService.createPayment(inv2.id(), "pay-r").payment();
        fx.ports.simulatePaymentAlreadyClosed(p2.markSucceeded("ch_webhook", 0, T0));
        int outboxBefore = fx.ports.allOutboxEvents().size();
        Payment raced = fx.paymentTxWriter.applyChargeResult(p2.id(),
                GatewayChargeOutcome.succeeded("ch_direct"), 1);
        assertEquals("ch_webhook", raced.chargeId());
        assertEquals(outboxBefore, fx.ports.allOutboxEvents().size());

        Invoice inv3 = fx.seedStandardInvoiceForNewOrg("org-race-2");
        fx.enqueueCharge(GatewayChargeOutcome.pending("ch_i2"));
        Payment p3 = fx.paymentService.createPayment(inv3.id(), "pay-r2").payment();
        fx.ports.simulatePaymentAlreadyClosed(p3.markSucceeded("ch_win", 0, T0));
        assertEquals("ch_win", fx.paymentTxWriter.applyChargeResult(
                p3.id(), GatewayChargeOutcome.declined("ch_lose", "x"), 1).chargeId());
        assertEquals(outboxBefore, fx.ports.allOutboxEvents().size());

        Invoice inv4 = fx.seedStandardInvoiceForNewOrg("org-race-3");
        fx.enqueueCharge(GatewayChargeOutcome.pending("ch_i3"));
        Payment p4 = fx.paymentService.createPayment(inv4.id(), "pay-r3").payment();
        fx.ports.simulatePaymentAlreadyClosed(p4.markSucceeded("ch_win2", 0, T0));
        assertEquals(PaymentStatus.SUCCEEDED, fx.paymentTxWriter.applyChargeResult(
                p4.id(), GatewayChargeOutcome.pending("ch_p2"), 1).status());
        fx.ports.simulatePaymentAlreadyClosed(p4.markSucceeded("ch_win2", 0, T0));
        assertFalse(fx.paymentTxWriter.settleAsyncSucceeded(p4.id(), "ch_late", null));
        fx.ports.simulatePaymentAlreadyClosed(p4.markSucceeded("ch_win2", 0, T0));
        assertFalse(fx.paymentTxWriter.settleAsyncFailed(p4.id(), "ch_late", "NOT_CHARGED"));
        assertEquals(outboxBefore, fx.ports.allOutboxEvents().size());

        Invoice inv5 = fx.seedStandardInvoiceForNewOrg("org-wh-d");
        fx.enqueueCharge(GatewayChargeOutcome.pending("ch_i5"), GatewayChargeOutcome.pending("ch_i6"),
                GatewayChargeOutcome.pending("ch_i7"));
        Payment p5 = fx.paymentService.createPayment(inv5.id(), "p5").payment();
        assertEquals(WebhookOutcomeKind.APPLIED, fx.webhookTxWriter.processEvent(new WebhookCommand(
                "evt_d1", WebhookEventType.CHARGE_DECLINED, "ch_d1", p5.id(), occurred, "card_declined")).outcome());
        assertEquals("DECLINED:card_declined", fx.paymentService.getById(p5.id()).failureReason());
        assertEquals(outboxBefore + 1, fx.ports.allOutboxEvents().size());

        Payment p6 = fx.paymentService.createPayment(
                fx.seedStandardInvoiceForNewOrg("org-wh-d2").id(), "p6").payment();
        assertEquals(WebhookOutcomeKind.APPLIED, fx.webhookTxWriter.processEvent(new WebhookCommand(
                "evt_d2", WebhookEventType.CHARGE_DECLINED, "ch_d2", p6.id(), occurred, null)).outcome());
        assertEquals("DECLINED:", fx.paymentService.getById(p6.id()).failureReason());

        Payment p7 = fx.paymentService.createPayment(
                fx.seedStandardInvoiceForNewOrg("org-wh-race").id(), "p7").payment();
        fx.ports.simulatePaymentAlreadyClosed(null);
        assertEquals(WebhookOutcomeKind.ALREADY_FINAL, fx.webhookTxWriter.processEvent(new WebhookCommand(
                "evt_r7", WebhookEventType.CHARGE_SUCCEEDED, "ch_r7", p7.id(), occurred, null)).outcome());
    }
}

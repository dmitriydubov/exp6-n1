package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.billing.domain.Account;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import com.example.billing.domain.RefundStatus;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class WebhookAndReconciliationServiceTest {

    @Test
    @DisplayName("AC-17, AC-18: applies webhook outcomes, uses occurredAt as paidAt, deduplicates all accepted events")
    @Tag("risk-replay")
    @Tag("risk-state")
    void appliesWebhooksAndDeduplicatesEvents() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice inv1 = fx.createSampleInvoice();
        fx.gateway.enqueueCharge(GatewayChargeOutcome.pending("ch_init"));
        Payment p1 = fx.paymentService.createPayment(new CreatePaymentCommand(inv1.id(), "pay-1")).payment();

        String occurred = "2027-03-10T11:59:00Z";
        byte[] okBody = ("{\"eventId\":\"evt_1\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_9\","
                + "\"merchantReference\":\"" + p1.id() + "\",\"occurredAt\":\"" + occurred
                + "\",\"declineCode\":null}").getBytes(StandardCharsets.UTF_8);
        WebhookResult applied = fx.webhookService.handle(fx.signWebhook(okBody), okBody);
        assertEquals(WebhookOutcome.APPLIED, applied.outcome());
        Payment settled = fx.paymentService.getById(p1.id());
        assertEquals(PaymentStatus.SUCCEEDED, settled.status());
        assertEquals("ch_9", settled.chargeId());
        assertEquals(fx.base.clock.instant(), settled.updatedAt());
        Invoice paid = fx.base.invoiceService.getById(inv1.id());
        assertEquals(InvoiceStatus.PAID, paid.status());
        assertEquals(Instant.parse(occurred), paid.paidAt());
        JsonNode outboxJson = fx.json.readTree(fx.outbox.all().get(0).payload());
        assertEquals(occurred, outboxJson.get("paidAt").asString());

        assertEquals(WebhookOutcome.DUPLICATE, fx.webhookService.handle(fx.signWebhook(okBody), okBody).outcome());
        assertEquals(1, fx.outbox.all().size());

        byte[] unknownBody = ("{\"eventId\":\"evt_2\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_9\","
                + "\"merchantReference\":\"unknown-1\",\"occurredAt\":\"" + occurred + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        assertEquals(WebhookOutcome.UNKNOWN_PAYMENT,
                fx.webhookService.handle(fx.signWebhook(unknownBody), unknownBody).outcome());
        assertEquals(WebhookOutcome.DUPLICATE,
                fx.webhookService.handle(fx.signWebhook(unknownBody), unknownBody).outcome());

        byte[] finalBody = ("{\"eventId\":\"evt_3\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_9\","
                + "\"merchantReference\":\"" + p1.id() + "\",\"occurredAt\":\"" + occurred + "\"}")
                .getBytes(StandardCharsets.UTF_8);
        assertEquals(WebhookOutcome.ALREADY_FINAL,
                fx.webhookService.handle(fx.signWebhook(finalBody), finalBody).outcome());
        assertEquals(WebhookOutcome.DUPLICATE,
                fx.webhookService.handle(fx.signWebhook(finalBody), finalBody).outcome());

        Account acc2 = fx.base.accountService.create(new CreateAccountCommand("org-b", "Org B"));
        Invoice inv2 = fx.base.subscriptionService.create(
                new CreateSubscriptionCommand(acc2.id(), "PAY_M", 1, "2027-03-01")).initialInvoice();
        fx.gateway.enqueueCharge(GatewayChargeOutcome.pending("ch_dec_init"));
        Payment p2 = fx.paymentService.createPayment(new CreatePaymentCommand(inv2.id(), "pay-2")).payment();
        byte[] declBody = ("{\"eventId\":\"evt_4\",\"type\":\"charge.declined\",\"chargeId\":\"ch_dec\","
                + "\"merchantReference\":\"" + p2.id() + "\",\"occurredAt\":\"" + occurred
                + "\",\"declineCode\":\"card_declined\"}").getBytes(StandardCharsets.UTF_8);
        assertEquals(WebhookOutcome.APPLIED, fx.webhookService.handle(fx.signWebhook(declBody), declBody).outcome());
        Payment failed = fx.paymentService.getById(p2.id());
        assertEquals(PaymentStatus.FAILED, failed.status());
        assertEquals("DECLINED:card_declined", failed.failureReason());
        assertEquals("ch_dec", failed.chargeId());
        assertEquals(InvoiceStatus.OPEN, fx.base.invoiceService.getById(inv2.id()).status());

        byte[] declinedFinal = ("{\"eventId\":\"evt_5\",\"type\":\"charge.declined\",\"chargeId\":\"ch_dec\","
                + "\"merchantReference\":\"" + p2.id() + "\",\"occurredAt\":\"" + occurred
                + "\",\"declineCode\":\"again\"}").getBytes(StandardCharsets.UTF_8);
        assertEquals(WebhookOutcome.ALREADY_FINAL,
                fx.webhookService.handle(fx.signWebhook(declinedFinal), declinedFinal).outcome());
        BillingException unauth = assertThrows(BillingException.class,
                () -> fx.webhookService.handle(null, declinedFinal));
        assertEquals(BillingException.Kind.UNAUTHORIZED, unauth.kind());
    }

    @Test
    @DisplayName("AC-20, AC-21, AC-39: reconciles stuck payments and refunds at exact stuck-after boundary")
    @Tag("risk-time")
    @Tag("risk-state")
    void reconcilesStuckPaymentsAndRefunds() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice inv1 = fx.createSampleInvoice();
        fx.gateway.enqueueCharge(GatewayChargeOutcome.transientFailure(),
                GatewayChargeOutcome.transientFailure(), GatewayChargeOutcome.transientFailure());
        Payment p1 = fx.paymentService.createPayment(new CreatePaymentCommand(inv1.id(), "p1")).payment();

        fx.base.setNow(Instant.parse("2027-03-10T12:14:59Z"));
        ReconciliationResult early = fx.reconciliationService.reconcile();
        assertEquals(new ReconciliationResult(0, 0, 0, 0), early);
        assertEquals(0, fx.gateway.chargeStatusCalls.size());

        Instant tBoundary = Instant.parse("2027-03-10T12:15:00Z");
        fx.base.setNow(tBoundary);
        int invLocksBefore = fx.base.invoiceForUpdateCalls();
        fx.gateway.enqueueChargeStatus(GatewayChargeOutcome.pending("ch_p"));
        assertEquals(new ReconciliationResult(1, 0, 0, 1), fx.reconciliationService.reconcile());
        fx.gateway.enqueueChargeStatus(GatewayChargeOutcome.transientFailure());
        assertEquals(new ReconciliationResult(1, 0, 0, 1), fx.reconciliationService.reconcile());
        assertEquals(invLocksBefore, fx.base.invoiceForUpdateCalls());

        fx.gateway.enqueueChargeStatus(GatewayChargeOutcome.succeeded("ch_7"));
        assertEquals(new ReconciliationResult(1, 1, 0, 0), fx.reconciliationService.reconcile());
        assertEquals(PaymentStatus.SUCCEEDED, fx.paymentService.getById(p1.id()).status());
        assertEquals("ch_7", fx.paymentService.getById(p1.id()).chargeId());
        assertEquals(tBoundary, fx.base.invoiceService.getById(inv1.id()).paidAt());

        fx.gateway.enqueueRefund(GatewayRefundOutcome.transientFailure(),
                GatewayRefundOutcome.transientFailure(), GatewayRefundOutcome.transientFailure());
        var ref1 = fx.refundService.createRefund(new CreateRefundCommand(p1.id(), "r1", "30.00")).refund();
        Account acc2 = fx.base.accountService.create(new CreateAccountCommand("org-r2", "R2"));
        Invoice inv2 = fx.base.subscriptionService.create(
                new CreateSubscriptionCommand(acc2.id(), "PAY_M", 1, "2027-03-01")).initialInvoice();
        fx.gateway.enqueueCharge(GatewayChargeOutcome.pending("ch_s2"));
        Payment p2 = fx.paymentService.createPayment(new CreatePaymentCommand(inv2.id(), "p2")).payment();

        fx.base.setNow(tBoundary.plus(Duration.ofMinutes(15)));
        fx.gateway.enqueueChargeStatus(GatewayChargeOutcome.notFound());
        fx.gateway.enqueueRefundStatus(GatewayRefundOutcome.succeeded("re_7"));
        assertEquals(new ReconciliationResult(2, 1, 1, 0), fx.reconciliationService.reconcile());
        assertEquals("NOT_CHARGED", fx.paymentService.getById(p2.id()).failureReason());
        assertEquals(RefundStatus.SUCCEEDED, fx.refunds.findById(ref1.id()).orElseThrow().status());

        fx.gateway.enqueueRefund(GatewayRefundOutcome.transientFailure(),
                GatewayRefundOutcome.transientFailure(), GatewayRefundOutcome.transientFailure());
        var ref2 = fx.refundService.createRefund(new CreateRefundCommand(p1.id(), "r2", "10.00")).refund();
        fx.gateway.enqueueRefund(GatewayRefundOutcome.transientFailure(),
                GatewayRefundOutcome.transientFailure(), GatewayRefundOutcome.transientFailure());
        var ref3 = fx.refundService.createRefund(new CreateRefundCommand(p1.id(), "r3", "10.00")).refund();
        fx.gateway.enqueueCharge(GatewayChargeOutcome.pending("ch_dec"));
        Payment p3 = fx.paymentService.createPayment(new CreatePaymentCommand(inv2.id(), "p3")).payment();

        fx.base.setNow(fx.base.clock.instant().plus(Duration.ofMinutes(15)));
        int payLocksBefore = fx.base.payments.forUpdateCalls();
        fx.gateway.enqueueChargeStatus(GatewayChargeOutcome.declined("ch_dec", "expired"));
        fx.gateway.enqueueRefundStatus(GatewayRefundOutcome.transientFailure(),
                GatewayRefundOutcome.failed("re_f"), GatewayRefundOutcome.notFound());
        assertEquals(new ReconciliationResult(3, 0, 2, 1), fx.reconciliationService.reconcile());
        assertEquals(payLocksBefore + 1, fx.base.payments.forUpdateCalls());
        assertEquals("DECLINED:expired", fx.paymentService.getById(p3.id()).failureReason());
        assertEquals("FAILED", fx.refunds.findById(ref3.id()).orElseThrow().failureReason());
        assertEquals(new ReconciliationResult(1, 0, 1, 0), fx.reconciliationService.reconcile());
        assertEquals("NOT_REFUNDED", fx.refunds.findById(ref2.id()).orElseThrow().failureReason());

        assertEquals(ReconcileTransition.ALREADY_CLOSED,
                fx.paymentSteps.reconcileChargeOutcome(p1, GatewayChargeOutcome.succeeded("ch_x")));
        assertEquals(ReconcileTransition.ALREADY_CLOSED,
                fx.refundSteps.reconcileRefundOutcome(ref1, GatewayRefundOutcome.succeeded("re_x")));
        assertEquals(ReconcileTransition.STILL_PENDING,
                fx.paymentSteps.reconcileChargeOutcome(
                        fx.paymentSteps.initiatePayment(inv2.id(), "p4").payment(),
                        GatewayChargeOutcome.pending("ch_p4")));
        var ref4 = fx.refundSteps.initiateRefund(p1.id(), "r4", com.example.billing.domain.Money.parse("5.00")).refund();
        assertEquals(ReconcileTransition.STILL_PENDING,
                fx.refundSteps.reconcileRefundOutcome(ref4, GatewayRefundOutcome.transientFailure()));
    }

    @Test
    @DisplayName("AC-30: publishes outbox events in seq order, stops on failure, resumes on next run")
    @Tag("risk-order")
    @Tag("risk-time")
    void publishesOutboxInOrderAndResumesAfterFailure() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Instant t0 = fx.base.clock.instant();
        fx.outbox.insert(new OutboxEvent("e1", 0L, "INVOICE", "i1", "INVOICE_PAID", "{}", t0, null));
        fx.outbox.insert(new OutboxEvent("e2", 0L, "PAYMENT", "p2", "PAYMENT_FAILED", "{}", t0, null));
        fx.outbox.insert(new OutboxEvent("e3", 0L, "PAYMENT", "p3", "PAYMENT_REFUNDED", "{}", t0, null));

        List<String> delivered = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        OutboxService failing = new OutboxService(fx.outbox, event -> {
            if (calls.incrementAndGet() == 2) {
                throw new IllegalStateException("broker down");
            }
            delivered.add(event.id());
        }, fx.outboxTxSteps);

        Instant t1 = t0.plusSeconds(5);
        fx.base.setNow(t1);
        assertThrows(IllegalStateException.class, failing::publishPending);
        assertEquals(List.of("e1"), delivered);
        assertEquals(t1, fx.outbox.all().get(0).publishedAt());
        assertNull(fx.outbox.all().get(1).publishedAt());
        assertNull(fx.outbox.all().get(2).publishedAt());

        Instant t2 = t1.plusSeconds(5);
        fx.base.setNow(t2);
        OutboxService healthy = new OutboxService(fx.outbox, e -> delivered.add(e.id()), fx.outboxTxSteps);
        assertEquals(2, healthy.publishPending());
        assertEquals(List.of("e1", "e2", "e3"), delivered);
        assertNotNull(fx.outbox.all().get(1).publishedAt());
        assertEquals(t2, fx.outbox.all().get(2).publishedAt());
        assertEquals(0, healthy.publishPending());
    }
}

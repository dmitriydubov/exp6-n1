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
import com.example.billing.domain.PaymentStatus;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class RefundAndReconcileUnitTest {

    private static final Instant T0 = Instant.parse("2027-03-10T12:00:00Z");

    @Test
    @DisplayName("AC-23, AC-24, AC-25: частичный и полный возврат, отказы шлюза, идемпотентность и конфликт суммы")
    @Tag("risk-money")
    @Tag("risk-replay")
    @Tag("risk-state")
    void processesPartialAndFullRefundsFailuresAndIdempotentReplays() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.seedStandardInvoice();
        Payment payment = fx.paymentService.createPayment(invoice.id(), "pay-1").payment();

        RefundWriteResult r1 = fx.refundService.createRefund(payment.id(), "ref-1", "30.00");
        assertFalse(r1.replayed());
        assertEquals(RefundStatus.SUCCEEDED, r1.refund().status());
        assertEquals("re_1", r1.refund().gatewayRefundId());
        assertEquals(PaymentStatus.PARTIALLY_REFUNDED, fx.paymentService.getById(payment.id()).status());
        assertEquals("30.00", fx.paymentService.getById(payment.id()).refundedAmount().toString());
        assertEquals(InvoiceStatus.PAID, fx.base.invoiceService.getById(invoice.id()).status());
        assertEquals("PAYMENT_REFUNDED", fx.ports.allOutboxEvents().get(1).eventType());
        assertEquals("PAYMENT_REFUNDED", fx.base.auditService.listByEntity("PAYMENT", payment.id()).get(1).eventType());

        assertTrue(fx.refundService.createRefund(payment.id(), "ref-1", "30").replayed());
        BillingException conflict = assertThrows(BillingException.class,
                () -> fx.refundService.createRefund(payment.id(), "ref-1", "31.00"));
        assertEquals("IDEMPOTENCY_CONFLICT", conflict.code());
        assertEquals("ref-1", conflict.detail());

        Refund winnerRef = new Refund("won-ref", payment.id(), "ref-race", Money.parse("5.00"), T0)
                .markFailed("re_w", "FAILED", T0);
        fx.ports.simulateRefundInsertRace(winnerRef);
        RefundWriteResult racedRef = fx.refundService.createRefund(payment.id(), "ref-race", "5.00");
        assertTrue(racedRef.replayed());
        assertEquals("won-ref", racedRef.refund().id());
        assertEquals(2, fx.refundService.listByPayment(payment.id()).size());

        fx.enqueueRefund(
                GatewayRefundOutcome.failed("re_fail"),
                GatewayRefundOutcome.rejected(400),
                GatewayRefundOutcome.rejected(409),
                GatewayRefundOutcome.rejected(422),
                GatewayRefundOutcome.transientError(),
                GatewayRefundOutcome.succeeded("re_2"));
        Refund failed = fx.refundService.createRefund(payment.id(), "ref-f", "10.00").refund();
        assertEquals(RefundStatus.FAILED, failed.status());
        assertEquals("FAILED", failed.failureReason());
        for (int code : List.of(400, 409, 422)) {
            Refund rej = fx.refundService.createRefund(payment.id(), "ref-r-" + code, "10.00").refund();
            assertEquals("GATEWAY_REJECTED:" + code, rej.failureReason());
        }
        assertEquals("30.00", fx.paymentService.getById(payment.id()).refundedAmount().toString());

        Refund r2 = fx.refundService.createRefund(payment.id(), "ref-2", "90.50").refund();
        assertEquals(RefundStatus.SUCCEEDED, r2.status());
        assertEquals(PaymentStatus.REFUNDED, fx.paymentService.getById(payment.id()).status());
        assertEquals("120.50", fx.paymentService.getById(payment.id()).refundedAmount().toString());

        assertTrue(fx.refundService.createRefund(payment.id(), "ref-1", "30.00").replayed());
        BillingException notRef = assertThrows(BillingException.class,
                () -> fx.refundService.createRefund(payment.id(), "ref-3", "0.01"));
        assertEquals("PAYMENT_NOT_REFUNDABLE", notRef.code());
        assertEquals("REFUNDED", notRef.detail());
    }

    @Test
    @DisplayName("AC-26, AC-37: порядок проверок возврата, учёт PENDING в остатке и условный переход")
    @Tag("risk-money")
    @Tag("risk-race")
    @Tag("risk-state")
    void enforcesRefundValidationRemainingBalanceWithPendingAndConditionalTransition() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice inv = fx.seedStandardInvoice();
        Payment payment = fx.paymentService.createPayment(inv.id(), "pay-1").payment();

        assertRefundErr("VALIDATION", "paymentId", () -> fx.refundService.createRefund("bad id", null, null));
        assertRefundErr("VALIDATION", "idempotencyKey", () -> fx.refundService.createRefund("missing-p", " ", null));
        assertRefundErr("VALIDATION", "amount", () -> fx.refundService.createRefund("missing-p", "rk", "0.00"));
        assertRefundErr("NOT_FOUND", "missing-p", () -> fx.refundService.createRefund("missing-p", "rk", "0.01"));
        assertRefundErr("NOT_FOUND", "missing-p", () -> fx.refundService.listByPayment("missing-p"));

        Invoice invPend = fx.seedStandardInvoiceForNewOrg("org-pend");
        fx.enqueueCharge(GatewayChargeOutcome.pending("ch_p"), GatewayChargeOutcome.declined("ch_d", "x"));
        Payment pPend = fx.paymentService.createPayment(invPend.id(), "pp").payment();
        Payment pFail = fx.paymentService.createPayment(
                fx.seedStandardInvoiceForNewOrg("org-fail").id(), "pf").payment();
        assertRefundErr("PAYMENT_NOT_REFUNDABLE", "PENDING", () -> fx.refundService.createRefund(pPend.id(), "r1", "1"));
        assertRefundErr("PAYMENT_NOT_REFUNDABLE", "FAILED", () -> fx.refundService.createRefund(pFail.id(), "r1", "1"));

        fx.refundService.createRefund(payment.id(), "ref-1", "30.00");
        fx.enqueueRefund(GatewayRefundOutcome.transientError(),
                GatewayRefundOutcome.transientError(), GatewayRefundOutcome.transientError());
        Refund pendingRef = fx.refundService.createRefund(payment.id(), "ref-2", "50.00").refund();
        assertEquals(RefundStatus.PENDING, pendingRef.status());
        assertRefundErr("REFUND_EXCEEDS_PAYMENT", "40.50",
                () -> fx.refundService.createRefund(payment.id(), "ref-over", "40.51"));
        assertEquals(RefundStatus.SUCCEEDED,
                fx.refundService.createRefund(payment.id(), "ref-exact", "40.50").refund().status());

        Refund closedRefund = pendingRef.markSucceeded("re_raced", T0);
        fx.ports.simulateRefundAlreadyClosed(closedRefund);
        int outboxBefore = fx.ports.allOutboxEvents().size();
        Refund raced = fx.refundTxWriter.applyRefundResult(pendingRef.id(), GatewayRefundOutcome.succeeded("re_late"));
        assertEquals("re_raced", raced.gatewayRefundId());
        assertEquals(outboxBefore, fx.ports.allOutboxEvents().size());
    }

    private static void assertRefundErr(String code, String detail, Runnable call) {
        BillingException ex = assertThrows(BillingException.class, call::run);
        assertEquals(code, ex.code());
        assertEquals(detail, ex.detail());
    }

    @Test
    @DisplayName("AC-20, AC-21: сверка зависших платежей и возвратов по границе времени и всем ответам шлюза")
    @Tag("risk-time")
    @Tag("risk-infra-errors")
    void reconcilesStuckPaymentsAndRefundsAcrossThresholdAndGatewayResponses() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice s1 = fx.seedStandardInvoice();
        Invoice s2 = fx.seedStandardInvoiceForNewOrg("org-2");
        Invoice s3 = fx.seedStandardInvoiceForNewOrg("org-3");
        Invoice s4 = fx.seedStandardInvoiceForNewOrg("org-4");

        Payment settled = fx.paymentService.createPayment(s4.id(), "p-ok").payment();
        fx.enqueueCharge(
                GatewayChargeOutcome.pending("c1"),
                GatewayChargeOutcome.pending("c2"),
                GatewayChargeOutcome.pending("c3"));
        Payment p1 = fx.paymentService.createPayment(s1.id(), "p1").payment();
        Payment p2 = fx.paymentService.createPayment(s2.id(), "p2").payment();
        Payment p3 = fx.paymentService.createPayment(s3.id(), "p3").payment();

        fx.enqueueRefund(
                GatewayRefundOutcome.transientError(), GatewayRefundOutcome.transientError(),
                GatewayRefundOutcome.transientError(), GatewayRefundOutcome.transientError(),
                GatewayRefundOutcome.transientError(), GatewayRefundOutcome.transientError());
        Refund r1 = fx.refundService.createRefund(settled.id(), "r1", "20.00").refund();
        Refund r2 = fx.refundService.createRefund(settled.id(), "r2", "30.00").refund();

        fx.base.setNow(Instant.parse("2027-03-10T12:14:59Z"));
        assertEquals(new ReconcileResult(0, 0, 0, 0), fx.reconcileService.reconcile());
        assertTrue(fx.chargeStatusCalls.isEmpty());

        fx.base.setNow(Instant.parse("2027-03-10T12:15:00Z"));
        fx.enqueueChargeStatus(
                GatewayStatusOutcome.succeeded("ch_7"),
                GatewayStatusOutcome.declined("ch_8", "expired"),
                GatewayStatusOutcome.pending("c3"));
        fx.enqueueRefundStatus(
                GatewayRefundStatusOutcome.succeeded("re_7"),
                GatewayRefundStatusOutcome.transientError());
        assertEquals(new ReconcileResult(5, 2, 1, 2), fx.reconcileService.reconcile());
        assertEquals(Instant.parse("2027-03-10T12:15:00Z"), fx.base.invoiceService.getById(s1.id()).paidAt());
        assertEquals(PaymentStatus.SUCCEEDED, fx.paymentService.getById(p1.id()).status());
        assertEquals(PaymentStatus.FAILED, fx.paymentService.getById(p2.id()).status());
        assertEquals("DECLINED:expired", fx.paymentService.getById(p2.id()).failureReason());
        assertTrue(fx.ports.allOutboxEvents().stream().anyMatch(e -> e.payload().contains("DECLINED:expired")));
        assertEquals(PaymentStatus.PENDING, fx.paymentService.getById(p3.id()).status());
        assertEquals(RefundStatus.SUCCEEDED, fx.ports.refunds.findById(r1.id()).orElseThrow().status());
        assertEquals(RefundStatus.PENDING, fx.ports.refunds.findById(r2.id()).orElseThrow().status());

        assertFalse(fx.refundTxWriter.settleFromReconcile(r2.id(), GatewayRefundStatusOutcome.transientError()));
        fx.ports.simulateRefundAlreadyClosed(null);
        assertFalse(fx.refundTxWriter.settleFromReconcile(r2.id(), GatewayRefundStatusOutcome.succeeded("re_x")));
        fx.ports.simulateRefundAlreadyClosed(null);
        assertFalse(fx.refundTxWriter.settleFromReconcile(r2.id(), GatewayRefundStatusOutcome.failed("re_x")));

        fx.enqueueRefund(GatewayRefundOutcome.transientError(),
                GatewayRefundOutcome.transientError(), GatewayRefundOutcome.transientError());
        fx.base.setNow(T0);
        Refund r3 = fx.refundService.createRefund(settled.id(), "r3", "10.00").refund();
        fx.base.setNow(Instant.parse("2027-03-10T12:15:00Z"));
        fx.enqueueChargeStatus(GatewayStatusOutcome.notFound());
        fx.enqueueRefundStatus(GatewayRefundStatusOutcome.notFound(), GatewayRefundStatusOutcome.failed("re_f3"));
        assertEquals(new ReconcileResult(3, 0, 3, 0), fx.reconcileService.reconcile());
        assertEquals("NOT_CHARGED", fx.paymentService.getById(p3.id()).failureReason());
        assertEquals("NOT_REFUNDED", fx.ports.refunds.findById(r2.id()).orElseThrow().failureReason());
        assertEquals("FAILED", fx.ports.refunds.findById(r3.id()).orElseThrow().failureReason());
    }

    @Test
    @DisplayName("AC-30: публикация outbox в порядке seq, остановка на сбое и продолжение со следующего")
    @Tag("risk-order")
    void publishesOutboxInSeqOrderStopsOnFailureAndResumesFromFailedEvent() {
        PaymentTestFixture fx = new PaymentTestFixture();
        fx.ports.outbox.insert(new OutboxEvent("ob-1", "INVOICE", "i-1", "INVOICE_PAID", "{}", T0));
        fx.ports.outbox.insert(new OutboxEvent("ob-2", "PAYMENT", "p-1", "PAYMENT_FAILED", "{}", T0));
        fx.ports.outbox.insert(new OutboxEvent("ob-3", "PAYMENT", "p-2", "PAYMENT_REFUNDED", "{}", T0));

        Instant publishTime = T0.plusSeconds(10);
        fx.base.setNow(publishTime);
        fx.failPublishOnCall(2);
        assertThrows(IllegalStateException.class, fx.outboxService::publishPendingBatch);

        List<OutboxEvent> afterFail = fx.ports.allOutboxEvents();
        assertEquals(publishTime, afterFail.get(0).publishedAt());
        assertNull(afterFail.get(1).publishedAt());
        assertNull(afterFail.get(2).publishedAt());
        assertEquals(List.of("ob-1"), fx.publishedEvents.stream().map(OutboxEvent::id).toList());

        fx.failPublishOnCall(-1);
        assertEquals(2, fx.outboxService.publishPendingBatch());
        assertEquals(List.of("ob-1", "ob-2", "ob-3"), fx.publishedEvents.stream().map(OutboxEvent::id).toList());
        assertEquals(0, fx.outboxService.publishPendingBatch());
    }
}

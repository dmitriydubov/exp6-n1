package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundDraft;
import com.example.billing.domain.RefundPolicy;
import com.example.billing.domain.RefundStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class RefundServiceTest {

    @Test
    @DisplayName("AC-23, AC-25: executes partial/full refunds, updates payment, emits outbox/audit, replays idempotently")
    @Tag("risk-money")
    @Tag("risk-replay")
    @Tag("risk-state")
    void refundsPartiallyFullyAndReplaysIdempotently() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.createSampleInvoice();
        Payment payment = fx.paymentService.createPayment(new CreatePaymentCommand(invoice.id(), "pay-1")).payment();

        RefundWriteResult r1 = fx.refundService.createRefund(new CreateRefundCommand(payment.id(), "ref-1", "30.00"));
        assertFalse(r1.replayed());
        assertEquals(RefundStatus.SUCCEEDED, r1.refund().status());
        assertEquals("re_1", r1.refund().gatewayRefundId());
        assertNull(r1.refund().failureReason());
        assertEquals(PaymentStatus.PARTIALLY_REFUNDED, fx.paymentService.getById(payment.id()).status());
        assertEquals(Money.parse("30.00"), fx.paymentService.getById(payment.id()).refundedAmount());
        assertEquals(InvoiceStatus.PAID, fx.base.invoiceService.getById(invoice.id()).status());

        JsonNode payload = fx.json.readTree(fx.outbox.all().get(1).payload());
        assertEquals(payment.id(), payload.get("paymentId").asString());
        assertEquals(r1.refund().id(), payload.get("refundId").asString());
        assertEquals("30.00", payload.get("amount").asString());
        assertEquals("30.00", payload.get("refundedTotal").asString());
        assertEquals("PAYMENT_REFUNDED", fx.base.auditService.listByEntity("PAYMENT", payment.id()).get(1).eventType());

        RefundWriteResult replaySame = fx.refundService.createRefund(new CreateRefundCommand(payment.id(), "ref-1", "30"));
        assertTrue(replaySame.replayed());
        assertEquals(r1.refund().id(), replaySame.refund().id());
        assertEquals(1, fx.gateway.refundCalls.size());
        assertError(() -> fx.refundService.createRefund(new CreateRefundCommand(payment.id(), "ref-1", "31.00")),
                BillingException.Kind.CONFLICT, "IDEMPOTENCY_CONFLICT", "ref-1");

        RefundWriteResult r2 = fx.refundService.createRefund(new CreateRefundCommand(payment.id(), "ref-2", "90.50"));
        assertEquals(RefundStatus.SUCCEEDED, r2.refund().status());
        assertEquals(PaymentStatus.REFUNDED, fx.paymentService.getById(payment.id()).status());
        assertEquals(Money.parse("120.50"), fx.paymentService.getById(payment.id()).refundedAmount());
        assertEquals(2, fx.refundService.listByPayment(payment.id()).size());

        assertTrue(fx.refundService.createRefund(new CreateRefundCommand(payment.id(), "ref-1", "30.00")).replayed());
        assertError(() -> fx.refundService.createRefund(new CreateRefundCommand(payment.id(), "ref-3", "0.01")),
                BillingException.Kind.UNPROCESSABLE, "PAYMENT_NOT_REFUNDABLE", "REFUNDED");
    }

    @Test
    @DisplayName("AC-24, AC-26, AC-37: handles gateway refund failures, balance guards, and conditional transitions")
    @Tag("risk-money")
    @Tag("risk-state")
    @Tag("risk-race")
    void handlesGatewayFailuresBalanceGuardsAndConditionalTransitions() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.createSampleInvoice();
        Payment payment = fx.paymentService.createPayment(new CreatePaymentCommand(invoice.id(), "pay-1")).payment();

        fx.gateway.enqueueRefund(GatewayRefundOutcome.failed("re_2"));
        Refund failed = fx.refundService.createRefund(new CreateRefundCommand(payment.id(), "rf-1", "30.00")).refund();
        assertEquals(RefundStatus.FAILED, failed.status());
        assertEquals("re_2", failed.gatewayRefundId());
        assertEquals("FAILED", failed.failureReason());
        assertEquals(Money.ZERO, fx.paymentService.getById(payment.id()).refundedAmount());
        assertEquals(1, fx.outbox.all().size());

        for (int code : new int[] {400, 409, 422}) {
            fx.gateway.enqueueRefund(GatewayRefundOutcome.rejected(code));
            Refund rej = fx.refundService.createRefund(
                    new CreateRefundCommand(payment.id(), "rf-rej-" + code, "10.00")).refund();
            assertEquals(RefundStatus.FAILED, rej.status());
            assertEquals("GATEWAY_REJECTED:" + code, rej.failureReason());
        }

        fx.gateway.enqueueRefund(GatewayRefundOutcome.transientFailure(), GatewayRefundOutcome.succeeded("re_ok"));
        Refund okAfterRetry = fx.refundService.createRefund(
                new CreateRefundCommand(payment.id(), "rf-ok", "30.00")).refund();
        assertEquals(RefundStatus.SUCCEEDED, okAfterRetry.status());

        fx.gateway.enqueueRefund(GatewayRefundOutcome.transientFailure(),
                GatewayRefundOutcome.transientFailure(), GatewayRefundOutcome.transientFailure());
        Refund pending = fx.refundService.createRefund(
                new CreateRefundCommand(payment.id(), "rf-pend", "50.00")).refund();
        assertEquals(RefundStatus.PENDING, pending.status());

        assertError(() -> fx.refundService.createRefund(new CreateRefundCommand(payment.id(), "rf-over", "40.51")),
                BillingException.Kind.UNPROCESSABLE, "REFUND_EXCEEDS_PAYMENT", "40.50");
        assertEquals(RefundStatus.SUCCEEDED, fx.refundService.createRefund(
                new CreateRefundCommand(payment.id(), "rf-exact", "40.50")).refund().status());
    }

    @Test
    @DisplayName("AC-25, AC-26, AC-37: validates refund preconditions, insert races, and already-closed transitions")
    @Tag("risk-race")
    @Tag("risk-replay")
    void validatesPreconditionsInsertRacesAndAlreadyClosed() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.createSampleInvoice();
        assertError(() -> fx.refundService.createRefund(new CreateRefundCommand("bad id", "k", "1.00")),
                BillingException.Kind.INVALID, "VALIDATION", "paymentId");
        assertError(() -> fx.refundService.createRefund(new CreateRefundCommand("missing", "bad key", "1.00")),
                BillingException.Kind.INVALID, "VALIDATION", "idempotencyKey");
        assertError(() -> fx.refundService.createRefund(new CreateRefundCommand("missing", "k1", "0.00")),
                BillingException.Kind.INVALID, "VALIDATION", "amount");
        assertError(() -> fx.refundService.createRefund(new CreateRefundCommand("missing", "k1", "1.00")),
                BillingException.Kind.NOT_FOUND, "NOT_FOUND", "missing");
        assertError(() -> fx.refundService.listByPayment("missing"),
                BillingException.Kind.NOT_FOUND, "NOT_FOUND", "missing");

        fx.gateway.enqueueCharge(GatewayChargeOutcome.pending("ch_p"));
        Payment pendPay = fx.paymentService.createPayment(new CreatePaymentCommand(invoice.id(), "p-pend")).payment();
        assertError(() -> fx.refundService.createRefund(new CreateRefundCommand(pendPay.id(), "r1", "1.00")),
                BillingException.Kind.UNPROCESSABLE, "PAYMENT_NOT_REFUNDABLE", "PENDING");

        fx.base.payments.putDirect(new Payment(pendPay.id(), pendPay.invoiceId(), pendPay.accountId(),
                pendPay.idempotencyKey(), pendPay.amount(), Money.ZERO, PaymentStatus.SUCCEEDED,
                "ch_p", null, 1, pendPay.createdAt(), pendPay.updatedAt()));
        Refund racedWinner = RefundPolicy.createPending(
                new RefundDraft("ref-w", pendPay.id(), "r-race", Money.parse("10.00"), fx.base.clock.instant()));
        fx.refunds.simulateInsertRace(racedWinner);
        RefundWriteResult raced = fx.refundService.createRefund(new CreateRefundCommand(pendPay.id(), "r-race", "10.00"));
        assertTrue(raced.replayed());
        assertEquals("ref-w", raced.refund().id());
        fx.refunds.simulateInsertRace(null);
        assertError(() -> fx.refundService.createRefund(new CreateRefundCommand(pendPay.id(), "r-race-2", "10.00")),
                BillingException.Kind.CONFLICT, "IDEMPOTENCY_CONFLICT", "r-race-2");
        fx.refunds.clearInsertRace();

        Refund init = fx.refundSteps.initiateRefund(pendPay.id(), "r-cond", Money.parse("10.00")).refund();
        fx.refunds.setForceAlreadyClosed(true);
        assertEquals(RefundStatus.PENDING,
                fx.refundSteps.recordRefundOutcome(init, GatewayRefundOutcome.succeeded("re_9")).status());
        assertEquals(RefundStatus.PENDING,
                fx.refundSteps.recordRefundOutcome(init, GatewayRefundOutcome.failed("re_9")).status());
        assertEquals(RefundStatus.PENDING,
                fx.refundSteps.recordRefundOutcome(init, GatewayRefundOutcome.rejected(422)).status());
        assertEquals(Money.ZERO, fx.paymentService.getById(pendPay.id()).refundedAmount());
    }

    private static void assertError(Runnable call, BillingException.Kind kind, String code, String detail) {
        BillingException ex = assertThrows(BillingException.class, call::run);
        assertEquals(kind, ex.kind());
        assertEquals(code, ex.code());
        assertEquals(detail, ex.detail());
    }
}

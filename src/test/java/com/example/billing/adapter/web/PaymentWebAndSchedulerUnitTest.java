package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.scheduling.OutboxPublishScheduler;
import com.example.billing.adapter.scheduling.ReconciliationScheduler;
import com.example.billing.adapter.web.PaymentViews.PaymentRequest;
import com.example.billing.adapter.web.PaymentViews.PaymentView;
import com.example.billing.adapter.web.PaymentViews.ReconciliationView;
import com.example.billing.adapter.web.PaymentViews.RefundRequest;
import com.example.billing.adapter.web.PaymentViews.RefundView;
import com.example.billing.adapter.web.PaymentViews.WebhookAckView;
import com.example.billing.application.BillingException;
import com.example.billing.application.GatewayChargeOutcome;
import com.example.billing.application.GatewayRefundOutcome;
import com.example.billing.application.OutboxService;
import com.example.billing.application.PaymentTestFixture;
import com.example.billing.domain.Invoice;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

class PaymentWebAndSchedulerUnitTest {

    @Test
    @DisplayName("AC-1, AC-3, AC-12, AC-20, AC-23, AC-27, AC-30: exercises payment controllers and schedulers")
    void exercisesPaymentControllersAndSchedulers() {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice invoice = fx.createSampleInvoice();
        PaymentController payCtrl = new PaymentController(fx.paymentService);
        RefundController refCtrl = new RefundController(fx.refundService);
        PaymentWebhookController whCtrl = new PaymentWebhookController(fx.webhookService);
        PaymentReconciliationController recCtrl = new PaymentReconciliationController(fx.reconciliationService);

        fx.gateway.enqueueCharge(GatewayChargeOutcome.pending("ch_p"));
        ResponseEntity<PaymentView> accepted = payCtrl.create(invoice.id(), new PaymentRequest("p-1"));
        assertEquals(HttpStatus.ACCEPTED, accepted.getStatusCode());
        assertEquals("PENDING", accepted.getBody().status());
        assertFalse(accepted.getBody().replayed());

        ResponseEntity<PaymentView> replay = payCtrl.create(invoice.id(), new PaymentRequest("p-1"));
        assertEquals(HttpStatus.OK, replay.getStatusCode());
        assertTrue(replay.getBody().replayed());
        assertEquals("p-1", fx.base.payments.findById(accepted.getBody().id()).orElseThrow().idempotencyKey());
        assertEquals(accepted.getBody().id(), payCtrl.get(accepted.getBody().id()).id());
        assertEquals(accepted.getBody().id(), payCtrl.listByInvoice(invoice.id()).get(0).id());

        String whJson = "{\"eventId\":\"evt_ctrl\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_p\","
                + "\"merchantReference\":\"" + accepted.getBody().id()
                + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":null}";
        byte[] whBytes = whJson.getBytes(StandardCharsets.UTF_8);
        WebhookAckView ack = whCtrl.receive(fx.signWebhook(whBytes), whBytes);
        assertEquals("evt_ctrl", ack.eventId());
        assertEquals("APPLIED", ack.outcome());
        BillingException missingSig = Assertions.assertThrows(BillingException.class, () -> whCtrl.receive(null, whBytes));
        assertEquals(BillingException.Kind.UNAUTHORIZED, missingSig.kind());
        BillingException nullBody = Assertions.assertThrows(
                BillingException.class, () -> whCtrl.receive(fx.signWebhook(new byte[0]), null));
        assertEquals(BillingException.Kind.INVALID, nullBody.kind());
        assertEquals("body", nullBody.detail());

        fx.gateway.enqueueRefund(GatewayRefundOutcome.transientFailure(),
                GatewayRefundOutcome.transientFailure(), GatewayRefundOutcome.transientFailure());
        ResponseEntity<RefundView> refAccepted = refCtrl.create(
                accepted.getBody().id(), new RefundRequest("rk-1", "20.00"));
        assertEquals(HttpStatus.ACCEPTED, refAccepted.getStatusCode());
        assertEquals("PENDING", refAccepted.getBody().status());

        ResponseEntity<RefundView> refReplay = refCtrl.create(
                accepted.getBody().id(), new RefundRequest("rk-1", "20.00"));
        assertEquals(HttpStatus.OK, refReplay.getStatusCode());
        assertTrue(refReplay.getBody().replayed());

        fx.gateway.enqueueRefund(GatewayRefundOutcome.succeeded("re_2"));
        ResponseEntity<RefundView> refCreated = refCtrl.create(
                accepted.getBody().id(), new RefundRequest("rk-2", "10.00"));
        assertEquals(HttpStatus.CREATED, refCreated.getStatusCode());
        assertEquals(refAccepted.getBody().id(), refCtrl.list(accepted.getBody().id()).get(0).id());

        fx.base.setNow(fx.base.clock.instant().plus(Duration.ofMinutes(20)));
        fx.gateway.enqueueRefundStatus(GatewayRefundOutcome.succeeded("re_1"));
        ReconciliationView rec = recCtrl.reconcile();
        assertEquals(1, rec.checked());
        assertEquals(1, rec.succeeded());

        new ReconciliationScheduler(fx.reconciliationService).runReconciliation();
        OutboxService outboxService = new OutboxService(fx.outbox, fx.publishedEvents::add, fx.outboxTxSteps);
        new OutboxPublishScheduler(outboxService).publishOutbox();
        assertFalse(fx.publishedEvents.isEmpty());
    }
}

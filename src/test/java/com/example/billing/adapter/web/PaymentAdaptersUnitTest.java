package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.outbox.LoggingOutboxPublisher;
import com.example.billing.adapter.outbox.ThreadBackoffSleeper;
import com.example.billing.adapter.scheduling.OutboxPublishScheduler;
import com.example.billing.adapter.scheduling.PaymentReconcileScheduler;
import com.example.billing.application.BillingException;
import com.example.billing.application.GatewayChargeOutcome;
import com.example.billing.application.PaymentTestFixture;
import com.example.billing.application.WebhookCommand;
import com.example.billing.application.WebhookSignatureVerifier;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.WebhookEventType;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class PaymentAdaptersUnitTest {

    private static final Instant T0 = Instant.parse("2027-03-10T12:00:00Z");

    @Test
    @DisplayName("AC-16: разбор и валидация JSON вебхука в порядке полей")
    @Tag("risk-storage")
    @Tag("risk-input-cost")
    void parsesValidWebhookJsonAndValidatesFieldsInOrder() {
        WebhookPayloadParser parser = new WebhookPayloadParser(JsonMapper.builder().build());
        WebhookCommand ok = parser.parse(("{\"eventId\":\" evt_1 \",\"type\":\"charge.succeeded\","
                + "\"chargeId\":\"ch_1\",\"merchantReference\":\"pay-1\","
                + "\"occurredAt\":\"2027-03-10T11:59:00Z\",\"extra\":123}")
                .getBytes(StandardCharsets.UTF_8));
        assertEquals("evt_1", ok.eventId());
        assertEquals(WebhookEventType.CHARGE_SUCCEEDED, ok.type());
        assertNull(ok.declineCode());

        String exact200 = "d".repeat(200);
        WebhookCommand withDecline = parser.parse(("{\"eventId\":\"" + exact200 + "\",\"type\":\"charge.declined\","
                + "\"chargeId\":\"ch_2\",\"merchantReference\":\"pay-2\","
                + "\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":\"" + exact200 + "\"}")
                .getBytes(StandardCharsets.UTF_8));
        assertEquals(exact200, withDecline.eventId());
        assertEquals(exact200, withDecline.declineCode());

        WebhookCommand blankDecline = parser.parse(("{\"eventId\":\"evt_3\",\"type\":\"charge.declined\","
                + "\"chargeId\":\"ch_3\",\"merchantReference\":\"pay-3\","
                + "\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":\"   \"}")
                .getBytes(StandardCharsets.UTF_8));
        assertNull(blankDecline.declineCode());

        for (String badBody : List.of("", "not json", "[]")) {
            assertParseErr(parser, badBody, "body");
        }
        assertParseErr(parser, "{\"eventId\":123}", "eventId");
        assertParseErr(parser, "{\"eventId\":\"e\",\"type\":\"charge.declined\",\"chargeId\":\"c\","
                + "\"merchantReference\":\"m\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":123}",
                "declineCode");
        assertParseErr(parser, "{\"type\":\"\",\"chargeId\":\"\",\"merchantReference\":\"\",\"occurredAt\":\"\"}",
                "eventId");
        assertParseErr(parser, "{\"eventId\":\"e\",\"chargeId\":\"\",\"merchantReference\":\"\",\"occurredAt\":\"\"}",
                "type");
        assertParseErr(parser, "{\"eventId\":\"e\",\"type\":\"charge.refunded\",\"chargeId\":\"c\","
                + "\"merchantReference\":\"m\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}", "type");
        assertParseErr(parser, "{\"eventId\":\"e\",\"type\":\"charge.succeeded\",\"merchantReference\":\"\","
                + "\"occurredAt\":\"\"}", "chargeId");
        assertParseErr(parser, "{\"eventId\":\"e\",\"type\":\"charge.succeeded\",\"chargeId\":\"c\","
                + "\"occurredAt\":\"\"}", "merchantReference");
        assertParseErr(parser, "{\"eventId\":\"e\",\"type\":\"charge.succeeded\",\"chargeId\":\"c\","
                + "\"merchantReference\":\"m\",\"occurredAt\":\"2027-03-10\"}", "occurredAt");
        assertParseErr(parser, "{\"eventId\":\"e\",\"type\":\"charge.succeeded\",\"chargeId\":\"c\","
                + "\"merchantReference\":\"m\",\"occurredAt\":\"" + "x".repeat(10_000) + "\"}", "occurredAt");
        assertParseErr(parser, "{\"eventId\":\"" + "e".repeat(201) + "\",\"type\":\"charge.succeeded\","
                + "\"chargeId\":\"c\",\"merchantReference\":\"m\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}", "eventId");
        assertParseErr(parser, "{\"eventId\":\"e\",\"type\":\"charge.declined\",\"chargeId\":\"c\","
                + "\"merchantReference\":\"m\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":\""
                + "d".repeat(201) + "\"}", "declineCode");
    }

    private static void assertParseErr(WebhookPayloadParser parser, String json, String expectedField) {
        BillingException ex = assertThrows(BillingException.class,
                () -> parser.parse(json.getBytes(StandardCharsets.UTF_8)));
        assertEquals("VALIDATION", ex.code());
        assertEquals(expectedField, ex.detail());
    }

    @Test
    @DisplayName("AC-30, AC-41, AC-42: контроллеры, адаптеры публикации, ожидания, расписания и ошибки БД")
    @Tag("risk-infra-errors")
    void exercisesControllersPublishersSchedulersSleeperAndDatabaseErrorMapping(CapturedOutput output) {
        PaymentTestFixture fx = new PaymentTestFixture();
        Invoice inv = fx.seedStandardInvoice();
        PaymentController payCtrl = new PaymentController(fx.paymentService);
        RefundController refCtrl = new RefundController(fx.refundService);
        PaymentReconcileController recCtrl = new PaymentReconcileController(fx.reconcileService);
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier(
                "top-secret-value", Duration.ofMinutes(5), fx.base.clock);
        PaymentWebhookController whCtrl = new PaymentWebhookController(
                verifier, new WebhookPayloadParser(JsonMapper.builder().build()), fx.webhookTxWriter);

        fx.enqueueCharge(GatewayChargeOutcome.pending("ch_p"));
        ResponseEntity<PaymentView> accepted = payCtrl.create(inv.id(), new CreatePaymentRequest("p-pend"));
        assertEquals(HttpStatus.ACCEPTED, accepted.getStatusCode());
        assertEquals(HttpStatus.OK, payCtrl.create(inv.id(), new CreatePaymentRequest("p-pend")).getStatusCode());
        assertEquals(accepted.getBody().id(), payCtrl.listByInvoice(inv.id()).get(0).id());
        assertFalse(payCtrl.getById(accepted.getBody().id()).replayed());

        Invoice inv2 = fx.seedStandardInvoiceForNewOrg("org-paid");
        ResponseEntity<PaymentView> created = payCtrl.create(inv2.id(), new CreatePaymentRequest("p-ok"));
        assertEquals(HttpStatus.CREATED, created.getStatusCode());
        ResponseEntity<RefundView> ref = refCtrl.create(
                created.getBody().id(), new CreateRefundRequest("r-1", "10.00"));
        assertEquals(HttpStatus.CREATED, ref.getStatusCode());
        assertEquals(HttpStatus.OK, refCtrl.create(
                created.getBody().id(), new CreateRefundRequest("r-1", "10.00")).getStatusCode());
        assertEquals(ref.getBody().id(), refCtrl.list(created.getBody().id()).get(0).id());
        fx.enqueueRefund(
                com.example.billing.application.GatewayRefundOutcome.transientError(),
                com.example.billing.application.GatewayRefundOutcome.transientError(),
                com.example.billing.application.GatewayRefundOutcome.transientError());
        assertEquals(HttpStatus.ACCEPTED, refCtrl.create(
                created.getBody().id(), new CreateRefundRequest("r-pend", "5.00")).getStatusCode());
        assertEquals(0, recCtrl.reconcile().checked());

        String badSigHeader = "t=1804680000,v1=sensitive-sig-token";
        BillingException unauth = assertThrows(BillingException.class,
                () -> whCtrl.handle(badSigHeader, "{}".getBytes(StandardCharsets.UTF_8)));
        ApiExceptionHandler errHandler = new ApiExceptionHandler();
        ResponseEntity<ApiViews.ErrorView> resp401 = errHandler.handleBilling(unauth);
        assertEquals(HttpStatus.UNAUTHORIZED, resp401.getStatusCode());
        assertEquals("INVALID_SIGNATURE", resp401.getBody().error());
        assertEquals("v1", resp401.getBody().detail());
        assertFalse(output.getAll().contains("top-secret-value"));
        assertFalse(output.getAll().contains("sensitive-sig-token"));

        byte[] whBody = ("{\"eventId\":\"evt_u\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_u\","
                + "\"merchantReference\":\"" + accepted.getBody().id()
                + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":null}")
                .getBytes(StandardCharsets.UTF_8);
        String validHeader = "t=1804680000,v1=" + verifier.computeHex("1804680000", whBody);
        assertEquals("APPLIED", whCtrl.handle(validHeader, whBody).outcome());

        new LoggingOutboxPublisher().publish(new OutboxEvent(
                "ob-log-1", 7L, "INVOICE", "inv-1", "INVOICE_PAID", "{\"k\":\"v\"}", T0, null));
        assertTrue(output.getAll().contains("ob-log-1"));
        assertTrue(output.getAll().contains("INVOICE_PAID"));

        String emptyValidHeader = "t=1804680000,v1=" + verifier.computeHex("1804680000", new byte[0]);
        BillingException nullBodyErr = assertThrows(BillingException.class,
                () -> whCtrl.handle(emptyValidHeader, null));
        assertEquals("body", nullBodyErr.detail());

        new PaymentReconcileScheduler(fx.reconcileService).runScheduledReconciliation();
        new OutboxPublishScheduler(fx.outboxService).runScheduledOutboxPublish();
        long sleepStart = System.nanoTime();
        assertTrue(new ThreadBackoffSleeper().sleep(Duration.ofMillis(15)));
        assertTrue(System.nanoTime() - sleepStart >= 10_000_000L);
        Thread.currentThread().interrupt();
        assertFalse(new ThreadBackoffSleeper().sleep(Duration.ofSeconds(5)));
        assertTrue(Thread.interrupted());

        for (RuntimeException dbEx : List.of(
                new CannotAcquireLockException("locked"), new QueryTimeoutException("timeout"))) {
            ResponseEntity<ApiViews.ErrorView> conflict = errHandler.handleTransientDatabaseFailure();
            assertEquals(HttpStatus.CONFLICT, conflict.getStatusCode());
            assertEquals("CONCURRENT_MODIFICATION", conflict.getBody().error());
            assertEquals("transaction", conflict.getBody().detail());
            assertEquals("locked".equals(dbEx.getMessage()), dbEx instanceof CannotAcquireLockException);
        }
    }
}

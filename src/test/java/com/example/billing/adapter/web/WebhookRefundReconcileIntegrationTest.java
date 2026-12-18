package com.example.billing.adapter.web;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.web.PaymentIntegrationTestSupport.StubReply;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

@Tag("no-mutate")
class WebhookRefundReconcileIntegrationTest extends PaymentIntegrationBase {

    @Test
    @DisplayName("AC-14, AC-15, AC-16: verifies HMAC over raw bytes, tolerance edges, and validation order")
    @Tag("risk-input-cost")
    @Tag("risk-time")
    @Tag("risk-storage")
    void verifiesWebhookSignaturesRawBytesAndValidation() throws Exception {
        InvoiceFixture fx = createOpenInvoice();
        STUB.enqueueChargePost(StubReply.ok(201, "{\"chargeId\":\"ch_p\",\"status\":\"PENDING\",\"declineCode\":null}"));
        String payId = post("/api/invoices/" + fx.invoiceId() + "/payments", "{\"idempotencyKey\":\"p1\"}")
                .json().get("id").asString();

        byte[] invalidJson = "not json".getBytes(StandardCharsets.UTF_8);
        HttpReply noHeader = postWebhook(null, invalidJson, "text/plain");
        assertEquals(401, noHeader.status());
        assertEquals("INVALID_SIGNATURE", noHeader.json().get("error").asString());
        assertEquals("Gateway-Signature", noHeader.json().get("detail").asString());

        long start = System.nanoTime();
        HttpReply huge = postWebhook("t=1804680000,v1=" + "a".repeat(4000), invalidJson, "application/json");
        assertEquals(401, huge.status());
        assertTrue(Duration.ofNanos(System.nanoTime() - start).toMillis() < 1000L);

        HttpReply stale = postWebhook("t=999999999999999999,v1=deadbeef", invalidJson, "application/json");
        assertEquals(401, stale.status());
        assertEquals("STALE_SIGNATURE", stale.json().get("error").asString());
        assertEquals("t", stale.json().get("detail").asString());

        String pretty = "{\n  \"declineCode\" : null,\n  \"occurredAt\" : \"2027-03-10T11:59:00Z\",\n"
                + "  \"merchantReference\" : \"" + payId + "\",\n  \"chargeId\" : \"ch_9\",\n"
                + "  \"type\" : \"charge.succeeded\",\n  \"eventId\" : \"evt_raw_1\"\n}";
        byte[] prettyBytes = pretty.getBytes(StandardCharsets.UTF_8);
        String compact = JSON.writeValueAsString(JSON.readTree(pretty));
        String compactSig = sign(PaymentIntegrationTestSupport.DEFAULT_SECRET, 1804680000L,
                compact.getBytes(StandardCharsets.UTF_8));
        HttpReply wrongCompact = postWebhook(compactSig, prettyBytes, "application/json");
        assertEquals(401, wrongCompact.status());
        assertEquals("v1", wrongCompact.json().get("detail").asString());

        String upperSig = signDefault(prettyBytes).replace("v1=", "v1=").toUpperCase(Locale.ROOT).replace("T=", "t=").replace("V1=", "v1=");
        assertEquals(401, postWebhook(upperSig, prettyBytes, "application/json").status());
        assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM payment_gateway_events").query(Long.class).single());

        HttpReply lowerBound = postWebhook(
                sign(PaymentIntegrationTestSupport.DEFAULT_SECRET, 1804679700L, prettyBytes),
                prettyBytes, "application/json");
        assertEquals(200, lowerBound.status());
        assertEquals("APPLIED", lowerBound.json().get("outcome").asString());

        byte[] badBody = "[]".getBytes(StandardCharsets.UTF_8);
        HttpReply badJsonResp = postWebhook(signDefault(badBody), badBody, "application/json");
        assertEquals(400, badJsonResp.status());
        assertEquals("body", badJsonResp.json().get("detail").asString());

        byte[] badType = ("{\"eventId\":\"evt_bad\",\"type\":\"charge.refunded\",\"chargeId\":\"c\","
                + "\"merchantReference\":\"p\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}")
                .getBytes(StandardCharsets.UTF_8);
        HttpReply badTypeResp = postWebhook(signDefault(badType), badType, "application/json");
        assertEquals(400, badTypeResp.status());
        assertEquals("type", badTypeResp.json().get("detail").asString());
        assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM payment_gateway_events").query(Long.class).single());
    }

    @Test
    @DisplayName("AC-17, AC-18, AC-30: applies webhook transitions, deduplicates, and publishes outbox asynchronously")
    @Tag("risk-replay")
    @Tag("risk-order")
    void appliesWebhooksDeduplicatesAndPublishesOutbox() throws Exception {
        InvoiceFixture f1 = createOpenInvoice();
        STUB.enqueueChargePost(StubReply.ok(201, "{\"chargeId\":\"ch_i\",\"status\":\"PENDING\",\"declineCode\":null}"));
        String p1 = post("/api/invoices/" + f1.invoiceId() + "/payments", "{\"idempotencyKey\":\"p1\"}")
                .json().get("id").asString();

        byte[] okEvent = ("{\"eventId\":\"evt_1\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_9\","
                + "\"merchantReference\":\"" + p1 + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":null}")
                .getBytes(StandardCharsets.UTF_8);
        HttpReply applied = postWebhook(signDefault(okEvent), okEvent, "application/json");
        assertEquals(200, applied.status());
        assertEquals("APPLIED", applied.json().get("outcome").asString());
        assertEquals("2027-03-10T11:59:00Z", get("/api/invoices/" + f1.invoiceId()).json().get("paidAt").asString());
        assertEquals("DUPLICATE", postWebhook(signDefault(okEvent), okEvent, "application/json")
                .json().get("outcome").asString());

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> assertNotNull(
                jdbc.sql("SELECT published_at FROM outbox_events WHERE event_type = 'INVOICE_PAID'")
                        .query(Object.class).single()));

        byte[] unknown = "{\"eventId\":\"evt_2\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_9\",\"merchantReference\":\"unknown-1\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}"
                .getBytes(StandardCharsets.UTF_8);
        assertEquals("UNKNOWN_PAYMENT", postWebhook(signDefault(unknown), unknown, "application/json")
                .json().get("outcome").asString());
        assertEquals("DUPLICATE", postWebhook(signDefault(unknown), unknown, "application/json")
                .json().get("outcome").asString());

        byte[] alreadyFinal = ("{\"eventId\":\"evt_3\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_9\","
                + "\"merchantReference\":\"" + p1 + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}")
                .getBytes(StandardCharsets.UTF_8);
        assertEquals("ALREADY_FINAL", postWebhook(signDefault(alreadyFinal), alreadyFinal, "application/json")
                .json().get("outcome").asString());
        assertEquals("DUPLICATE", postWebhook(signDefault(alreadyFinal), alreadyFinal, "application/json")
                .json().get("outcome").asString());

        InvoiceFixture f2 = createOpenInvoice();
        STUB.enqueueChargePost(StubReply.ok(201, "{\"chargeId\":\"ch_d0\",\"status\":\"PENDING\",\"declineCode\":null}"));
        String p2 = post("/api/invoices/" + f2.invoiceId() + "/payments", "{\"idempotencyKey\":\"p2\"}")
                .json().get("id").asString();
        byte[] declined = ("{\"eventId\":\"evt_4\",\"type\":\"charge.declined\",\"chargeId\":\"ch_d1\","
                + "\"merchantReference\":\"" + p2 + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\","
                + "\"declineCode\":\"card_declined\"}").getBytes(StandardCharsets.UTF_8);
        assertEquals("APPLIED", postWebhook(signDefault(declined), declined, "application/json")
                .json().get("outcome").asString());
        assertEquals("DECLINED:card_declined", get("/api/payments/" + p2).json().get("failureReason").asString());
        assertEquals("OPEN", get("/api/invoices/" + f2.invoiceId()).json().get("status").asString());
    }

    @Test
    @DisplayName("AC-23, AC-24, AC-25, AC-26, AC-27: executes partial refunds, replays, validation, and seq listing")
    @Tag("risk-input-cost")
    @Tag("risk-money")
    @Tag("risk-order")
    @Tag("risk-replay")
    @Tag("risk-state")
    @Tag("risk-storage")
    void executesRefundLifecycleValidationAndOrdering() throws Exception {
        InvoiceFixture fx = createOpenInvoice();
        String payId = post("/api/invoices/" + fx.invoiceId() + "/payments", "{\"idempotencyKey\":\"p1\"}")
                .json().get("id").asString();
        assertEquals(0, get("/api/payments/" + payId + "/refunds").json().size());

        long tStart = System.nanoTime();
        HttpReply expAmt = post("/api/payments/" + payId + "/refunds",
                "{\"idempotencyKey\":\"rb\",\"amount\":\"1E+20000000\"}");
        assertEquals(400, expAmt.status());
        assertEquals("amount", expAmt.json().get("detail").asString());
        assertTrue(Duration.ofNanos(System.nanoTime() - tStart).toMillis() < 1000L);
        assertEquals(400, post("/api/payments/bad%20id/refunds", "{\"idempotencyKey\":\"r\",\"amount\":\"1.00\"}").status());
        assertEquals(404, post("/api/payments/missing-p/refunds", "{\"idempotencyKey\":\"r\",\"amount\":\"1.00\"}").status());
        assertEquals(404, get("/api/payments/missing-p/refunds").status());

        HttpReply r1 = post("/api/payments/" + payId + "/refunds", "{\"idempotencyKey\":\"ref-1\",\"amount\":\"30.00\"}");
        assertEquals(201, r1.status());
        assertEquals("SUCCEEDED", r1.json().get("status").asString());
        assertEquals("re_1", r1.json().get("gatewayRefundId").asString());
        assertFalse(r1.json().get("replayed").asBoolean());
        assertEquals("PARTIALLY_REFUNDED", get("/api/payments/" + payId).json().get("status").asString());
        assertEquals("30.00", get("/api/payments/" + payId).json().get("refundedAmount").asString());
        assertEquals("PAID", get("/api/invoices/" + fx.invoiceId()).json().get("status").asString());

        HttpReply repSame = post("/api/payments/" + payId + "/refunds", "{\"idempotencyKey\":\"ref-1\",\"amount\":\"30\"}");
        assertEquals(200, repSame.status());
        assertTrue(repSame.json().get("replayed").asBoolean());
        HttpReply repDiff = post("/api/payments/" + payId + "/refunds", "{\"idempotencyKey\":\"ref-1\",\"amount\":\"31.00\"}");
        assertEquals(409, repDiff.status());
        assertEquals("IDEMPOTENCY_CONFLICT", repDiff.json().get("error").asString());

        STUB.enqueueRefundPost(StubReply.ok(201, "{\"refundId\":\"re_2\",\"status\":\"FAILED\"}"));
        HttpReply failedRef = post("/api/payments/" + payId + "/refunds", "{\"idempotencyKey\":\"ref-f\",\"amount\":\"10.00\"}");
        assertEquals(201, failedRef.status());
        assertEquals("FAILED", failedRef.json().get("status").asString());
        assertEquals("FAILED", failedRef.json().get("failureReason").asString());

        STUB.enqueueRefundPost(StubReply.ok(503, "{}"), StubReply.ok(503, "{}"), StubReply.ok(503, "{}"));
        HttpReply pendRef = post("/api/payments/" + payId + "/refunds", "{\"idempotencyKey\":\"ref-p\",\"amount\":\"50.00\"}");
        assertEquals(202, pendRef.status());
        HttpReply over = post("/api/payments/" + payId + "/refunds", "{\"idempotencyKey\":\"ref-over\",\"amount\":\"40.51\"}");
        assertEquals(422, over.status());
        assertEquals("REFUND_EXCEEDS_PAYMENT", over.json().get("error").asString());
        assertEquals("40.50", over.json().get("detail").asString());
        HttpReply exact = post("/api/payments/" + payId + "/refunds", "{\"idempotencyKey\":\"ref-exact\",\"amount\":\"40.50\"}");
        assertEquals(201, exact.status());

        HttpReply listed = get("/api/payments/" + payId + "/refunds");
        assertEquals(4, listed.json().size());
        assertEquals(r1.json().get("id").asString(), listed.json().get(0).get("id").asString());
        assertEquals(exact.json().get("id").asString(), listed.json().get(3).get("id").asString());
    }

    @Test
    @DisplayName("AC-20, AC-21, AC-22 (PT1H): reconciles stuck payments and refunds via POST /api/payments/reconcile")
    @Tag("risk-time")
    @Tag("risk-order")
    @Tag("risk-infra-errors")
    void reconcilesStuckPaymentsAndRefundsOnDemand() throws Exception {
        InvoiceFixture f1 = createOpenInvoice();
        STUB.enqueueChargePost(StubReply.ok(503, "{}"), StubReply.ok(503, "{}"), StubReply.ok(503, "{}"));
        String p1 = post("/api/invoices/" + f1.invoiceId() + "/payments", "{\"idempotencyKey\":\"p1\"}")
                .json().get("id").asString();

        clock.set(Instant.parse("2027-03-10T12:14:59Z"));
        STUB.requests.clear();
        JsonNode early = post("/api/payments/reconcile", "").json();
        assertEquals(0, early.get("checked").asInt());
        assertEquals(0, STUB.requests.size());

        clock.set(Instant.parse("2027-03-10T12:15:00Z"));
        STUB.enqueueChargeGet(StubReply.ok(503, "{}"));
        JsonNode transientRes = post("/api/payments/reconcile", "").json();
        assertEquals(1, transientRes.get("stillPending").asInt());
        assertEquals(1, STUB.requests.size());

        STUB.enqueueChargeGet(StubReply.ok(200, "{\"chargeId\":\"ch_7\",\"status\":\"SUCCEEDED\",\"declineCode\":null}"));
        JsonNode okRes = post("/api/payments/reconcile", "").json();
        assertEquals(1, okRes.get("succeeded").asInt());
        assertEquals("ch_7", get("/api/payments/" + p1).json().get("chargeId").asString());
        assertEquals("2027-03-10T12:15:00Z", get("/api/invoices/" + f1.invoiceId()).json().get("paidAt").asString());

        STUB.enqueueRefundPost(StubReply.ok(503, "{}"), StubReply.ok(503, "{}"), StubReply.ok(503, "{}"));
        String refId = post("/api/payments/" + p1 + "/refunds", "{\"idempotencyKey\":\"r1\",\"amount\":\"30.00\"}")
                .json().get("id").asString();

        InvoiceFixture f2 = createOpenInvoice();
        STUB.enqueueChargePost(StubReply.ok(503, "{}"), StubReply.ok(503, "{}"), StubReply.ok(503, "{}"));
        String p2 = post("/api/invoices/" + f2.invoiceId() + "/payments", "{\"idempotencyKey\":\"p2\"}")
                .json().get("id").asString();

        clock.set(Instant.parse("2027-03-10T12:30:00Z"));
        STUB.enqueueChargeGet(StubReply.ok(404, "{}"));
        STUB.enqueueRefundGet(StubReply.ok(200, "{\"refundId\":\"re_7\",\"status\":\"SUCCEEDED\"}"));
        JsonNode combined = post("/api/payments/reconcile", "").json();
        assertEquals(2, combined.get("checked").asInt());
        assertEquals(1, combined.get("succeeded").asInt());
        assertEquals(1, combined.get("failed").asInt());
        assertEquals("NOT_CHARGED", get("/api/payments/" + p2).json().get("failureReason").asString());
        assertEquals("re_7", get("/api/payments/" + p1 + "/refunds").json().get(0).get("gatewayRefundId").asString());
        assertEquals(refId, get("/api/payments/" + p1 + "/refunds").json().get(0).get("id").asString());
        assertEquals("30.00", get("/api/payments/" + p1).json().get("refundedAmount").asString());
    }
}

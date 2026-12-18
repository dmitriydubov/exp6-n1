package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.web.PaymentIntegrationTestSupport.StubReply;
import com.example.billing.adapter.web.PaymentIntegrationTestSupport.StubRequest;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

@Tag("no-mutate")
class PaymentFlowIntegrationTest extends PaymentIntegrationBase {

    @Test
    @DisplayName("AC-1, AC-10, AC-35: pays invoice via gateway outside tx, records outbox/audit, replays")
    @Tag("risk-storage")
    @Tag("risk-atomicity")
    @Tag("risk-replay")
    void paysInvoiceRecordsOutboxAuditAndReplays() throws Exception {
        InvoiceFixture fx = createOpenInvoice();
        int nonTxBefore = VERIFIED_NON_TX_CALLS.get();

        HttpReply reply = post("/api/invoices/" + fx.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}");
        assertEquals(201, reply.status());
        JsonNode body = reply.json();
        String paymentId = body.get("id").asString();
        assertEquals(fx.invoiceId(), body.get("invoiceId").asString());
        assertEquals(fx.accountId(), body.get("accountId").asString());
        assertEquals("120.50", body.get("amount").asString());
        assertEquals("0.00", body.get("refundedAmount").asString());
        assertEquals("SUCCEEDED", body.get("status").asString());
        assertEquals("ch_1", body.get("chargeId").asString());
        assertTrue(body.get("failureReason").isNull());
        assertEquals(1, body.get("attempts").asInt());
        assertEquals("2027-03-10T12:00:00Z", body.get("createdAt").asString());
        assertEquals("2027-03-10T12:00:00Z", body.get("updatedAt").asString());
        assertFalse(body.get("replayed").asBoolean());
        assertTrue(VERIFIED_NON_TX_CALLS.get() > nonTxBefore);

        assertEquals(1, STUB.requests.size());
        StubRequest sent = STUB.requests.get(0);
        assertEquals("POST", sent.method());
        assertEquals("/v1/charges", sent.path());
        assertEquals("application/json", sent.contentType());
        assertEquals(paymentId, sent.idempotencyKey());
        JsonNode sentJson = JSON.readTree(sent.body());
        assertEquals(paymentId, sentJson.get("merchantReference").asString());
        assertEquals("120.50", sentJson.get("amount").asString());
        assertEquals("USD", sentJson.get("currency").asString());
        assertEquals("Invoice " + fx.invoiceId(), sentJson.get("description").asString());

        HttpReply inv = get("/api/invoices/" + fx.invoiceId());
        assertEquals("PAID", inv.json().get("status").asString());
        assertEquals("2027-03-10T12:00:00Z", inv.json().get("paidAt").asString());

        List<Map<String, Object>> outbox = jdbc.sql("SELECT * FROM outbox_events ORDER BY seq ASC").query().listOfRows();
        assertEquals(1, outbox.size());
        assertEquals("INVOICE", outbox.get(0).get("aggregate_type"));
        assertEquals(fx.invoiceId(), outbox.get(0).get("aggregate_id"));
        assertEquals("INVOICE_PAID", outbox.get(0).get("event_type"));
        JsonNode outJson = JSON.readTree((String) outbox.get(0).get("payload"));
        assertEquals(fx.invoiceId(), outJson.get("invoiceId").asString());
        assertEquals(fx.accountId(), outJson.get("accountId").asString());
        assertEquals(fx.subscriptionId(), outJson.get("subscriptionId").asString());
        assertEquals(paymentId, outJson.get("paymentId").asString());
        assertEquals("120.50", outJson.get("amount").asString());
        assertEquals("2027-03-10T12:00:00Z", outJson.get("paidAt").asString());

        HttpReply payAudit = get("/api/audit-events?entityType=PAYMENT&entityId=" + paymentId);
        assertEquals(1, payAudit.json().size());
        assertEquals("PAYMENT_SUCCEEDED", payAudit.json().get(0).get("eventType").asString());
        HttpReply invAudit = get("/api/audit-events?entityType=INVOICE&entityId=" + fx.invoiceId());
        assertEquals("INVOICE_PAID", invAudit.json().get(invAudit.json().size() - 1).get("eventType").asString());

        HttpReply replay = post("/api/invoices/" + fx.invoiceId() + "/payments", "{\"idempotencyKey\":\" pay-1 \"}");
        assertEquals(200, replay.status());
        assertEquals(paymentId, replay.json().get("id").asString());
        assertTrue(replay.json().get("replayed").asBoolean());
        assertEquals(1, STUB.requests.size());
        assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM outbox_events").query(Long.class).single());
    }

    @Test
    @DisplayName("AC-3, AC-4, AC-5, AC-6, AC-7: handles PENDING, DECLINED, 422, transient retries, and exhaustion")
    @Tag("risk-infra-errors")
    void handlesGatewayOutcomesAndRetries() throws Exception {
        InvoiceFixture f1 = createOpenInvoice();
        STUB.enqueueChargePost(StubReply.ok(201, "{\"chargeId\":\"ch_2\",\"status\":\"PENDING\",\"declineCode\":null}"));
        HttpReply pend = post("/api/invoices/" + f1.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}");
        assertEquals(202, pend.status());
        assertEquals("PENDING", pend.json().get("status").asString());
        assertEquals("ch_2", pend.json().get("chargeId").asString());
        assertEquals(1, pend.json().get("attempts").asInt());
        assertTrue(pend.json().get("failureReason").isNull());
        assertEquals("OPEN", get("/api/invoices/" + f1.invoiceId()).json().get("status").asString());
        assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM outbox_events").query(Long.class).single());

        InvoiceFixture f2 = createOpenInvoice();
        STUB.enqueueChargePost(StubReply.ok(201,
                "{\"chargeId\":\"ch_3\",\"status\":\"DECLINED\",\"declineCode\":\"insufficient_funds\"}"));
        HttpReply dec = post("/api/invoices/" + f2.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}");
        assertEquals(201, dec.status());
        assertEquals("FAILED", dec.json().get("status").asString());
        assertEquals("DECLINED:insufficient_funds", dec.json().get("failureReason").asString());
        assertEquals("ch_3", dec.json().get("chargeId").asString());
        assertEquals("OPEN", get("/api/invoices/" + f2.invoiceId()).json().get("status").asString());
        HttpReply decReplay = post("/api/invoices/" + f2.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}");
        assertEquals(200, decReplay.status());
        assertTrue(decReplay.json().get("replayed").asBoolean());
        HttpReply afterDec = post("/api/invoices/" + f2.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-2\"}");
        assertEquals(201, afterDec.status());
        assertEquals("SUCCEEDED", afterDec.json().get("status").asString());

        InvoiceFixture f3 = createOpenInvoice();
        STUB.requests.clear();
        STUB.enqueueChargePost(StubReply.ok(422, "{\"error\":\"rejected\"}"));
        HttpReply rej = post("/api/invoices/" + f3.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-rej\"}");
        assertEquals(201, rej.status());
        assertEquals("FAILED", rej.json().get("status").asString());
        assertEquals("GATEWAY_REJECTED:422", rej.json().get("failureReason").asString());
        assertEquals(1, STUB.requests.size());

        InvoiceFixture f4 = createOpenInvoice();
        STUB.requests.clear();
        STUB.enqueueChargePost(StubReply.ok(503, "{}"), StubReply.ok(429, "{}"),
                StubReply.ok(201, "{\"chargeId\":\"ch_ok\",\"status\":\"SUCCEEDED\",\"declineCode\":null}"));
        HttpReply retried = post("/api/invoices/" + f4.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-ret\"}");
        assertEquals(201, retried.status());
        assertEquals(3, retried.json().get("attempts").asInt());
        assertEquals(3, STUB.requests.size());
        assertEquals(STUB.requests.get(0).idempotencyKey(), STUB.requests.get(2).idempotencyKey());
        assertEquals(STUB.requests.get(0).body(), STUB.requests.get(2).body());

        InvoiceFixture f5 = createOpenInvoice();
        STUB.requests.clear();
        STUB.enqueueChargePost(StubReply.ok(503, "{}"), StubReply.ok(503, "{}"), StubReply.ok(503, "{}"));
        HttpReply exhausted = post("/api/invoices/" + f5.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-exh\"}");
        assertEquals(202, exhausted.status());
        assertEquals("PENDING", exhausted.json().get("status").asString());
        assertTrue(exhausted.json().get("chargeId").isNull());
        assertEquals(3, exhausted.json().get("attempts").asInt());
        assertEquals(3, STUB.requests.size());
    }

    @Test
    @DisplayName("AC-9: persists PENDING before gateway call so concurrent reads, pay, and replays respond immediately")
    @Tag("risk-race")
    @Tag("risk-replay")
    void persistsPendingBeforeGatewayCall() throws Exception {
        InvoiceFixture fx = createOpenInvoice();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        STUB.setCustomHandler(req -> {
            entered.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
            return StubReply.ok(201, "{\"chargeId\":\"ch_rel\",\"status\":\"SUCCEEDED\",\"declineCode\":null}");
        });

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<HttpReply> inFlight = pool.submit(
                    () -> post("/api/invoices/" + fx.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}"));
            assertTrue(entered.await(5, TimeUnit.SECONDS));

            HttpReply list = get("/api/invoices/" + fx.invoiceId() + "/payments");
            assertEquals(200, list.status());
            assertEquals(1, list.json().size());
            String paymentId = list.json().get(0).get("id").asString();
            assertEquals("PENDING", list.json().get(0).get("status").asString());
            assertEquals(0, list.json().get(0).get("attempts").asInt());
            assertTrue(list.json().get(0).get("chargeId").isNull());

            HttpReply manualPay = post("/api/invoices/" + fx.invoiceId() + "/pay", "");
            assertEquals(409, manualPay.status());
            assertEquals("PAYMENT_IN_PROGRESS", manualPay.json().get("error").asString());
            assertEquals(paymentId, manualPay.json().get("detail").asString());

            HttpReply otherPay = post("/api/invoices/" + fx.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-2\"}");
            assertEquals(409, otherPay.status());
            assertEquals("PAYMENT_IN_PROGRESS", otherPay.json().get("error").asString());

            HttpReply replay = post("/api/invoices/" + fx.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}");
            assertEquals(200, replay.status());
            assertEquals("PENDING", replay.json().get("status").asString());
            assertTrue(replay.json().get("replayed").asBoolean());
            assertEquals(1, STUB.requests.size());

            release.countDown();
            HttpReply finished = inFlight.get(5, TimeUnit.SECONDS);
            assertEquals(201, finished.status());
            assertEquals("SUCCEEDED", finished.json().get("status").asString());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("AC-11, AC-12, AC-13, AC-34: enforces payment errors, ordering by seq, and manual pay/void guards")
    @Tag("risk-storage")
    @Tag("risk-order")
    @Tag("risk-state")
    @Tag("risk-contract")
    void enforcesErrorsOrderingAndManualInvoiceGuards() throws Exception {
        InvoiceFixture fx = createOpenInvoice();
        assertEquals("body", post("/api/invoices/" + fx.invoiceId() + "/payments", "{broken").json().get("detail").asString());
        assertEquals(400, post("/api/invoices/bad%20id/payments", "{}").status());
        assertEquals("invoiceId", post("/api/invoices/bad%20id/payments", "{}").json().get("detail").asString());
        assertEquals("idempotencyKey", post("/api/invoices/" + fx.invoiceId() + "/payments", "{}").json().get("detail").asString());
        assertEquals(404, post("/api/invoices/missing-inv/payments", "{\"idempotencyKey\":\"k1\"}").status());

        assertEquals(0, get("/api/invoices/" + fx.invoiceId() + "/payments").json().size());
        STUB.enqueueChargePost(StubReply.ok(201, "{\"chargeId\":\"ch_f\",\"status\":\"DECLINED\",\"declineCode\":\"x\"}"));
        String p1Id = post("/api/invoices/" + fx.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}")
                .json().get("id").asString();
        String p2Id = post("/api/invoices/" + fx.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-2\"}")
                .json().get("id").asString();

        HttpReply fetched = get("/api/payments/" + p2Id);
        assertEquals(200, fetched.status());
        assertFalse(fetched.json().get("replayed").asBoolean());
        HttpReply list = get("/api/invoices/" + fx.invoiceId() + "/payments");
        assertEquals(2, list.json().size());
        assertEquals(p1Id, list.json().get(0).get("id").asString());
        assertEquals(p2Id, list.json().get(1).get("id").asString());
        assertEquals(404, get("/api/payments/unknown-pay").status());
        assertEquals(404, get("/api/invoices/unknown-inv/payments").status());
        assertEquals(400, get("/api/payments/bad%20id").status());
        assertEquals(400, get("/api/invoices/bad%20id/payments").status());

        HttpReply paidInvPay = post("/api/invoices/" + fx.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-3\"}");
        assertEquals(422, paidInvPay.status());
        assertEquals("INVOICE_NOT_OPEN", paidInvPay.json().get("error").asString());

        InvoiceFixture fPending = createOpenInvoice();
        STUB.enqueueChargePost(StubReply.ok(201, "{\"chargeId\":\"ch_p\",\"status\":\"PENDING\",\"declineCode\":null}"));
        String pendId = post("/api/invoices/" + fPending.invoiceId() + "/payments", "{\"idempotencyKey\":\"p1\"}")
                .json().get("id").asString();
        HttpReply blockedPay = post("/api/invoices/" + fPending.invoiceId() + "/pay", "");
        assertEquals(409, blockedPay.status());
        assertEquals("PAYMENT_IN_PROGRESS", blockedPay.json().get("error").asString());
        assertEquals(pendId, blockedPay.json().get("detail").asString());
        HttpReply blockedVoid = post("/api/invoices/" + fPending.invoiceId() + "/void", "");
        assertEquals(409, blockedVoid.status());
        assertEquals(pendId, blockedVoid.json().get("detail").asString());

        InvoiceFixture fManual = createOpenInvoice();
        long outboxBefore = jdbc.sql("SELECT COUNT(*) FROM outbox_events").query(Long.class).single();
        HttpReply manualPaid = post("/api/invoices/" + fManual.invoiceId() + "/pay", "");
        assertEquals(200, manualPaid.status());
        assertEquals("PAID", manualPaid.json().get("status").asString());
        assertEquals(outboxBefore, jdbc.sql("SELECT COUNT(*) FROM outbox_events").query(Long.class).single());
        assertEquals(422, post("/api/invoices/" + fManual.invoiceId() + "/pay", "").status());

        InvoiceFixture fVoid = createOpenInvoice();
        assertEquals("VOID", post("/api/invoices/" + fVoid.invoiceId() + "/void", "").json().get("status").asString());
    }

    @Test
    @DisplayName("AC-31, AC-32: verifies Flyway V1/V2 history and outbox_events columns, types, and sequence")
    @Tag("risk-storage")
    @Tag("risk-order")
    void verifiesFlywayHistoryAndOutboxSchema() throws Exception {
        List<Map<String, Object>> history = jdbc.sql(
                "SELECT version, success FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank")
                .query().listOfRows();
        assertEquals(2, history.size());
        assertEquals("1", history.get(0).get("version"));
        assertEquals(Boolean.TRUE, history.get(0).get("success"));
        assertEquals("2", history.get(1).get("version"));
        assertEquals(Boolean.TRUE, history.get(1).get("success"));
        assertFalse(Files.exists(Path.of("src/main/resources/schema.sql")));

        List<Map<String, Object>> cols = jdbc.sql(
                "SELECT LOWER(column_name) AS col, character_maximum_length AS len, is_nullable AS nullable "
                        + "FROM information_schema.columns WHERE LOWER(table_name) = 'outbox_events'")
                .query().listOfRows();
        assertEquals(8, cols.size());
        Map<String, Map<String, Object>> byName = new java.util.HashMap<>();
        cols.forEach(c -> byName.put((String) c.get("col"), c));
        assertEquals(64L, ((Number) byName.get("id").get("len")).longValue());
        assertEquals(4000L, ((Number) byName.get("payload").get("len")).longValue());
        assertEquals("YES", byName.get("published_at").get("nullable"));
        assertNotNull(byName.get("seq"));

        InvoiceFixture fx = createOpenInvoice();
        STUB.enqueueChargePost(StubReply.ok(201, "{\"chargeId\":\"ch_f\",\"status\":\"DECLINED\",\"declineCode\":\"d\"}"));
        post("/api/invoices/" + fx.invoiceId() + "/payments", "{\"idempotencyKey\":\"o1\"}");
        String payId = post("/api/invoices/" + fx.invoiceId() + "/payments", "{\"idempotencyKey\":\"o2\"}")
                .json().get("id").asString();
        post("/api/payments/" + payId + "/refunds", "{\"idempotencyKey\":\"r1\",\"amount\":\"30.00\"}");

        List<Map<String, Object>> events = jdbc.sql("SELECT seq, event_type, payload FROM outbox_events ORDER BY seq ASC")
                .query().listOfRows();
        assertEquals(3, events.size());
        assertEquals("PAYMENT_FAILED", events.get(0).get("event_type"));
        assertEquals("INVOICE_PAID", events.get(1).get("event_type"));
        assertEquals("PAYMENT_REFUNDED", events.get(2).get("event_type"));
        assertTrue(((Number) events.get(0).get("seq")).longValue() < ((Number) events.get(1).get("seq")).longValue());
        assertTrue(((Number) events.get(1).get("seq")).longValue() < ((Number) events.get(2).get("seq")).longValue());
        assertNull(JSON.readTree((String) events.get(0).get("payload")).get("paidAt"));
        assertEquals(3, JSON.readTree((String) events.get(0).get("payload")).size());
        assertEquals(6, JSON.readTree((String) events.get(1).get("payload")).size());
        assertEquals(4, JSON.readTree((String) events.get(2).get("payload")).size());
    }
}

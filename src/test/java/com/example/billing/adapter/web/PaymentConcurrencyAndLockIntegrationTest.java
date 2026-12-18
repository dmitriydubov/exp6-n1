package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.web.PaymentIntegrationTestSupport.StubReply;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

@Tag("no-mutate")
class PaymentConcurrencyAndLockIntegrationTest extends PaymentIntegrationBase {

    @Autowired
    DataSource dataSource;

    @Test
    @DisplayName("AC-19: parallel identical webhooks, distinct webhooks, and webhook+reconcile emit single INVOICE_PAID")
    @Tag("risk-race")
    @Tag("risk-replay")
    void handlesConcurrentWebhooksAndReconcile() throws Exception {
        InvoiceFixture f1 = createOpenInvoice();
        STUB.enqueueChargePost(StubReply.ok(201, "{\"chargeId\":\"ch_c1\",\"status\":\"PENDING\",\"declineCode\":null}"));
        String p1 = post("/api/invoices/" + f1.invoiceId() + "/payments", "{\"idempotencyKey\":\"p1\"}")
                .json().get("id").asString();
        byte[] sameEvent = ("{\"eventId\":\"evt_race_1\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_c1\","
                + "\"merchantReference\":\"" + p1 + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}")
                .getBytes(StandardCharsets.UTF_8);
        String sig = signDefault(sameEvent);

        List<HttpReply> sameReplies = runConcurrently(10, i -> postWebhook(sig, sameEvent, "application/json"));
        assertEquals(0, sameReplies.stream().filter(r -> r.status() >= 500).count());
        assertEquals(1, sameReplies.stream().filter(r -> "APPLIED".equals(r.json().get("outcome").asString())).count());
        assertEquals(9, sameReplies.stream().filter(r -> "DUPLICATE".equals(r.json().get("outcome").asString())).count());
        assertEquals(1, countInvoicePaidOutbox(f1.invoiceId()));
        assertEquals(1, countPaymentSucceededAudit(p1));

        InvoiceFixture f2 = createOpenInvoice();
        STUB.enqueueChargePost(StubReply.ok(201, "{\"chargeId\":\"ch_c2\",\"status\":\"PENDING\",\"declineCode\":null}"));
        String p2 = post("/api/invoices/" + f2.invoiceId() + "/payments", "{\"idempotencyKey\":\"p2\"}")
                .json().get("id").asString();
        List<HttpReply> distinctReplies = runConcurrently(10, i -> {
            byte[] ev = ("{\"eventId\":\"evt_diff_" + i + "\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_c2\","
                    + "\"merchantReference\":\"" + p2 + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}")
                    .getBytes(StandardCharsets.UTF_8);
            return postWebhook(signDefault(ev), ev, "application/json");
        });
        assertEquals(0, distinctReplies.stream().filter(r -> r.status() >= 500).count());
        assertEquals(1, distinctReplies.stream().filter(r -> "APPLIED".equals(r.json().get("outcome").asString())).count());
        assertEquals(9, distinctReplies.stream().filter(r -> "ALREADY_FINAL".equals(r.json().get("outcome").asString())).count());
        assertEquals(1, countInvoicePaidOutbox(f2.invoiceId()));

        InvoiceFixture f3 = createOpenInvoice();
        STUB.enqueueChargePost(StubReply.ok(201, "{\"chargeId\":\"ch_c3\",\"status\":\"PENDING\",\"declineCode\":null}"));
        String p3 = post("/api/invoices/" + f3.invoiceId() + "/payments", "{\"idempotencyKey\":\"p3\"}")
                .json().get("id").asString();
        clock.set(Instant.parse("2027-03-10T12:20:00Z"));
        byte[] raceEv = ("{\"eventId\":\"evt_vs_rec\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_c3\","
                + "\"merchantReference\":\"" + p3 + "\",\"occurredAt\":\"2027-03-10T12:19:00Z\"}")
                .getBytes(StandardCharsets.UTF_8);
        String raceSig = signDefault(raceEv);
        List<HttpReply> whVsRec = runConcurrently(2, i -> i == 0
                ? postWebhook(raceSig, raceEv, "application/json")
                : post("/api/payments/reconcile", ""));
        assertEquals(0, whVsRec.stream().filter(r -> r.status() >= 500).count());
        assertEquals("SUCCEEDED", get("/api/payments/" + p3).json().get("status").asString());
        assertEquals(1, countInvoicePaidOutbox(f3.invoiceId()));
        assertEquals(1, countPaymentSucceededAudit(p3));
    }

    @Test
    @DisplayName("AC-28: parallel distinct and identical refunds never exceed payment amount")
    @Tag("risk-race")
    @Tag("risk-money")
    @Tag("risk-replay")
    void handlesConcurrentRefundsWithoutOverRefunding() throws Exception {
        InvoiceFixture f1 = createOpenInvoice();
        String p1 = post("/api/invoices/" + f1.invoiceId() + "/payments", "{\"idempotencyKey\":\"p1\"}")
                .json().get("id").asString();
        STUB.setCustomHandler(req -> new StubReply(201, "{\"refundId\":\"re_" + req.idempotencyKey()
                + "\",\"status\":\"SUCCEEDED\"}", 100L));

        List<HttpReply> distinct = runConcurrently(10, i -> post("/api/payments/" + p1 + "/refunds",
                "{\"idempotencyKey\":\"ref-" + i + "\",\"amount\":\"20.00\"}"));
        assertEquals(0, distinct.stream().filter(r -> r.status() >= 500).count());
        assertEquals(6, distinct.stream().filter(r -> r.status() == 201).count());
        assertEquals(4, distinct.stream().filter(r -> r.status() == 422
                && "REFUND_EXCEEDS_PAYMENT".equals(r.json().get("error").asString())).count());
        assertEquals("120.00", get("/api/payments/" + p1).json().get("refundedAmount").asString());
        assertEquals("PARTIALLY_REFUNDED", get("/api/payments/" + p1).json().get("status").asString());

        InvoiceFixture f2 = createOpenInvoice();
        STUB.reset();
        String p2 = post("/api/invoices/" + f2.invoiceId() + "/payments", "{\"idempotencyKey\":\"p2\"}")
                .json().get("id").asString();
        STUB.requests.clear();
        STUB.setCustomHandler(req -> new StubReply(201, "{\"refundId\":\"re_same\",\"status\":\"SUCCEEDED\"}", 100L));
        List<HttpReply> identical = runConcurrently(10, i -> post("/api/payments/" + p2 + "/refunds",
                "{\"idempotencyKey\":\"ref-x\",\"amount\":\"20.00\"}"));
        assertEquals(0, identical.stream().filter(r -> r.status() >= 500).count());
        assertEquals(1, STUB.requests.size());
        assertEquals(1, identical.stream().filter(r -> r.status() == 201 || r.status() == 202).count());
        assertEquals(9, identical.stream().filter(r -> r.status() == 200 && r.json().get("replayed").asBoolean()).count());
    }

    @Test
    @DisplayName("AC-29: parallel payments and races against manual pay/void allow at most one payment and one INVOICE_PAID")
    @Tag("risk-race")
    @Tag("risk-replay")
    void handlesConcurrentPaymentsAndManualPayOrVoid() throws Exception {
        InvoiceFixture f1 = createOpenInvoice();
        STUB.setCustomHandler(req -> new StubReply(201,
                "{\"chargeId\":\"ch_par\",\"status\":\"SUCCEEDED\",\"declineCode\":null}", 200L));
        List<HttpReply> distinct = runConcurrently(10, i -> post("/api/invoices/" + f1.invoiceId() + "/payments",
                "{\"idempotencyKey\":\"pay-" + i + "\"}"));
        assertEquals(0, distinct.stream().filter(r -> r.status() >= 500).count());
        assertEquals(1, STUB.requests.size());
        assertEquals(1, distinct.stream().filter(r -> r.status() == 201).count());
        assertEquals(9, distinct.stream().filter(r -> r.status() == 409 || r.status() == 422).count());
        assertEquals(1, countInvoicePaidOutbox(f1.invoiceId()));

        InvoiceFixture f2 = createOpenInvoice();
        STUB.requests.clear();
        List<HttpReply> identical = runConcurrently(10, i -> post("/api/invoices/" + f2.invoiceId() + "/payments",
                "{\"idempotencyKey\":\"pay-1\"}"));
        assertEquals(0, identical.stream().filter(r -> r.status() >= 500).count());
        assertEquals(1, STUB.requests.size());
        assertEquals(9, identical.stream().filter(r -> r.status() == 200 && r.json().get("replayed").asBoolean()).count());

        STUB.setCustomHandler(req -> new StubReply(201,
                "{\"chargeId\":\"ch_r\",\"status\":\"SUCCEEDED\",\"declineCode\":null}", 20L));
        for (int iter = 0; iter < 20; iter++) {
            InvoiceFixture fp = createOpenInvoice();
            List<HttpReply> payRace = runConcurrently(2, idx -> idx == 0
                    ? post("/api/invoices/" + fp.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}")
                    : post("/api/invoices/" + fp.invoiceId() + "/pay", ""));
            assertEquals(0, payRace.stream().filter(r -> r.status() >= 500).count());
            assertTrue((payRace.get(0).status() == 201) ^ (payRace.get(1).status() == 200));
            assertTrue(countInvoicePaidOutbox(fp.invoiceId()) <= 1);

            InvoiceFixture fv = createOpenInvoice();
            List<HttpReply> voidRace = runConcurrently(2, idx -> idx == 0
                    ? post("/api/invoices/" + fv.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}")
                    : post("/api/invoices/" + fv.invoiceId() + "/void", ""));
            assertEquals(0, voidRace.stream().filter(r -> r.status() >= 500).count());
            assertTrue((voidRace.get(0).status() == 201) ^ (voidRace.get(1).status() == 200));
        }
    }

    @Test
    @DisplayName("AC-42: held invoice row lock causes 409 CONCURRENT_MODIFICATION without calling gateway")
    @Tag("risk-infra-errors")
    @Tag("risk-race")
    void returns409OnDatabaseLockTimeoutWithoutCallingGateway() throws Exception {
        InvoiceFixture fx = createOpenInvoice();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService lockPool = Executors.newSingleThreadExecutor();
        try {
            Future<?> holder = lockPool.submit((Callable<Void>) () -> {
                try (Connection conn = dataSource.getConnection()) {
                    conn.setAutoCommit(false);
                    try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM invoices WHERE id = ? FOR UPDATE")) {
                        ps.setString(1, fx.invoiceId());
                        ps.executeQuery().next();
                    }
                    locked.countDown();
                    release.await(5, TimeUnit.SECONDS);
                    conn.rollback();
                }
                return null;
            });
            assertTrue(locked.await(5, TimeUnit.SECONDS));

            HttpReply blocked = post("/api/invoices/" + fx.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-lock\"}");
            assertEquals(409, blocked.status());
            assertEquals("CONCURRENT_MODIFICATION", blocked.json().get("error").asString());
            assertEquals("transaction", blocked.json().get("detail").asString());
            assertEquals(0, STUB.requests.size());
            assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM payments").query(Long.class).single());

            release.countDown();
            holder.get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
            lockPool.shutdownNow();
        }
    }

    private <T> List<T> runConcurrently(int threads, IntTask<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < threads; i++) {
                int idx = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return task.run(idx);
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            List<T> results = new ArrayList<>(threads);
            for (Future<T> f : futures) {
                results.add(f.get(15, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    @FunctionalInterface
    interface IntTask<T> {
        T run(int index) throws Exception;
    }

    private long countInvoicePaidOutbox(String invoiceId) {
        return jdbc.sql("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = :id AND event_type = 'INVOICE_PAID'")
                .param("id", invoiceId).query(Long.class).single();
    }

    private long countPaymentSucceededAudit(String paymentId) {
        return jdbc.sql("SELECT COUNT(*) FROM audit_events WHERE entity_id = :id AND event_type = 'PAYMENT_SUCCEEDED'")
                .param("id", paymentId).query(Long.class).single();
    }
}

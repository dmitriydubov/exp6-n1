package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Tag("no-mutate")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PaymentIntegrationBase.IntegrationTestConfig.class)
class ConcurrencyAndLockApiTest extends PaymentIntegrationBase {

    @Autowired
    private PlatformTransactionManager txManager;

    private static <T> List<T> runConcurrently(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch go = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        try {
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await(5, TimeUnit.SECONDS);
                    return task.call();
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            go.countDown();
            List<T> out = new ArrayList<>();
            for (Future<T> f : futures) {
                out.add(f.get(15, TimeUnit.SECONDS));
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("AC-19: параллельные доставки одинаковых и разных вебхуков и гонка вебхука со сверкой")
    @Tag("risk-race")
    @Tag("risk-replay")
    void deduplicatesConcurrentWebhooksAndReconciliationWithoutDoubleInvoicePaid() throws Exception {
        gatewayResponder = call -> new StubReply(201,
                "{\"chargeId\":\"ch_p\",\"status\":\"PENDING\",\"declineCode\":null}");

        SeededInvoice sSame = seedStandardInvoice();
        String pSame = postJson("/api/invoices/" + sSame.invoiceId() + "/payments", "{\"idempotencyKey\":\"k\"}")
                .json().get("id").asString();
        byte[] samePayload = ("{\"eventId\":\"evt_same\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_s\","
                + "\"merchantReference\":\"" + pSame + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}")
                .getBytes(StandardCharsets.UTF_8);
        List<Callable<ApiReply>> sameTasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            sameTasks.add(() -> postSignedWebhook(DEFAULT_SECRET, "1804680000", samePayload));
        }
        List<ApiReply> sameReplies = runConcurrently(sameTasks);
        assertTrue(sameReplies.stream().allMatch(r -> r.status() == 200));
        assertEquals(1L, sameReplies.stream().filter(r -> "APPLIED".equals(r.json().get("outcome").asString())).count());
        assertEquals(9L, sameReplies.stream().filter(r -> "DUPLICATE".equals(r.json().get("outcome").asString())).count());

        SeededInvoice sDiff = seedStandardInvoice();
        String pDiff = postJson("/api/invoices/" + sDiff.invoiceId() + "/payments", "{\"idempotencyKey\":\"k\"}")
                .json().get("id").asString();
        List<Callable<ApiReply>> diffTasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            int idx = i;
            diffTasks.add(() -> postSignedWebhook(DEFAULT_SECRET, "1804680000",
                    ("{\"eventId\":\"evt_d_" + idx + "\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_s\","
                            + "\"merchantReference\":\"" + pDiff + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}")
                            .getBytes(StandardCharsets.UTF_8)));
        }
        List<ApiReply> diffReplies = runConcurrently(diffTasks);
        assertTrue(diffReplies.stream().allMatch(r -> r.status() == 200));
        assertEquals(1L, diffReplies.stream().filter(r -> "APPLIED".equals(r.json().get("outcome").asString())).count());
        assertEquals(9L, diffReplies.stream().filter(r -> "ALREADY_FINAL".equals(r.json().get("outcome").asString())).count());

        SeededInvoice sRace = seedStandardInvoice();
        String pRace = postJson("/api/invoices/" + sRace.invoiceId() + "/payments", "{\"idempotencyKey\":\"k\"}")
                .json().get("id").asString();
        gatewayResponder = PaymentIntegrationBase::defaultStubResponse;
        testClock.setInstant(Instant.parse("2027-03-10T12:15:00Z"));
        byte[] raceWh = ("{\"eventId\":\"evt_rec\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_w\","
                + "\"merchantReference\":\"" + pRace + "\",\"occurredAt\":\"2027-03-10T12:14:00Z\"}")
                .getBytes(StandardCharsets.UTF_8);
        List<ApiReply> whVsRec = runConcurrently(List.of(
                () -> postSignedWebhook(DEFAULT_SECRET, String.valueOf(testClock.instant().getEpochSecond()), raceWh),
                () -> postJson("/api/payments/reconcile", "")));
        assertTrue(whVsRec.stream().allMatch(r -> r.status() == 200));
        for (String invId : List.of(sSame.invoiceId(), sDiff.invoiceId(), sRace.invoiceId())) {
            assertEquals(1L, jdbc.sql("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = :id "
                            + "AND event_type = 'INVOICE_PAID'").param("id", invId).query(Long.class).single());
        }
        for (String payId : List.of(pSame, pDiff, pRace)) {
            assertEquals(1L, jdbc.sql("SELECT COUNT(*) FROM audit_events WHERE entity_id = :id "
                            + "AND event_type = 'PAYMENT_SUCCEEDED'").param("id", payId).query(Long.class).single());
        }
    }

    @Test
    @DisplayName("AC-28: параллельные возвраты с разными и одинаковыми ключами не превышают сумму платежа")
    @Tag("risk-race")
    @Tag("risk-money")
    @Tag("risk-replay")
    void enforcesRefundCeilingAndIdempotencyUnderTenConcurrentThreads() throws Exception {
        SeededInvoice s1 = seedStandardInvoice();
        String p1 = postJson("/api/invoices/" + s1.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}")
                .json().get("id").asString();
        gatewayResponder = call -> new StubReply(201, "{\"refundId\":\"re_ok\",\"status\":\"SUCCEEDED\"}", 100L);

        List<Callable<ApiReply>> distinctTasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            int idx = i;
            distinctTasks.add(() -> postJson("/api/payments/" + p1 + "/refunds",
                    "{\"idempotencyKey\":\"ref-" + idx + "\",\"amount\":\"20.00\"}"));
        }
        List<ApiReply> distinct = runConcurrently(distinctTasks);
        assertTrue(distinct.stream().noneMatch(r -> r.status() >= 500));
        assertEquals(6L, distinct.stream().filter(r -> r.status() == 201).count());
        assertEquals(4L, distinct.stream().filter(r -> r.status() == 422).count());
        assertEquals("120.00", getJson("/api/payments/" + p1).json().get("refundedAmount").asString());
        assertEquals("PARTIALLY_REFUNDED", getJson("/api/payments/" + p1).json().get("status").asString());

        gatewayResponder = PaymentIntegrationBase::defaultStubResponse;
        SeededInvoice s2 = seedStandardInvoice();
        String p2 = postJson("/api/invoices/" + s2.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-2\"}")
                .json().get("id").asString();
        GATEWAY_CALLS.clear();
        gatewayResponder = call -> new StubReply(201, "{\"refundId\":\"re_dup\",\"status\":\"SUCCEEDED\"}", 100L);
        List<Callable<ApiReply>> dupRefundTasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            dupRefundTasks.add(() -> postJson("/api/payments/" + p2 + "/refunds",
                    "{\"idempotencyKey\":\"ref-x\",\"amount\":\"20.00\"}"));
        }
        List<ApiReply> dupRefunds = runConcurrently(dupRefundTasks);
        assertEquals(1, GATEWAY_CALLS.size());
        assertEquals(1, getJson("/api/payments/" + p2 + "/refunds").json().size());
        assertEquals(1L, dupRefunds.stream().filter(r -> r.status() == 201).count());
        assertEquals(9L, dupRefunds.stream()
                .filter(r -> r.status() == 200 && r.json().get("replayed").asBoolean()).count());
    }

    @Test
    @DisplayName("AC-29: параллельные платежи с разными и одинаковыми ключами и гонки с ручными pay и void")
    @Tag("risk-race")
    @Tag("risk-replay")
    void enforcesSinglePaymentAndExclusiveManualTransitionsUnderConcurrency() throws Exception {
        SeededInvoice sDiff = seedStandardInvoice();
        GATEWAY_CALLS.clear();
        gatewayResponder = call -> new StubReply(201,
                "{\"chargeId\":\"ch_ok\",\"status\":\"SUCCEEDED\",\"declineCode\":null}", 200L);
        List<Callable<ApiReply>> diffPayTasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            int idx = i;
            diffPayTasks.add(() -> postJson("/api/invoices/" + sDiff.invoiceId() + "/payments",
                    "{\"idempotencyKey\":\"pk-" + idx + "\"}"));
        }
        List<ApiReply> diffPays = runConcurrently(diffPayTasks);
        assertEquals(1, GATEWAY_CALLS.size());
        assertEquals(1, getJson("/api/invoices/" + sDiff.invoiceId() + "/payments").json().size());
        assertEquals(1L, diffPays.stream().filter(r -> r.status() == 201).count());
        assertEquals(9L, diffPays.stream().filter(r -> r.status() == 409 || r.status() == 422).count());

        SeededInvoice sSame = seedStandardInvoice();
        GATEWAY_CALLS.clear();
        List<Callable<ApiReply>> samePayTasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            samePayTasks.add(() -> postJson("/api/invoices/" + sSame.invoiceId() + "/payments",
                    "{\"idempotencyKey\":\"pay-1\"}"));
        }
        List<ApiReply> samePays = runConcurrently(samePayTasks);
        assertEquals(1, GATEWAY_CALLS.size());
        assertEquals(1L, samePays.stream().filter(r -> r.status() == 201).count());
        assertEquals(9L, samePays.stream()
                .filter(r -> r.status() == 200 && r.json().get("replayed").asBoolean()).count());

        gatewayResponder = call -> new StubReply(201,
                "{\"chargeId\":\"ch_ok\",\"status\":\"SUCCEEDED\",\"declineCode\":null}", 20L);
        for (int round = 0; round < 20; round++) {
            String action = round % 2 == 0 ? "/pay" : "/void";
            SeededInvoice sr = seedStandardInvoice();
            List<ApiReply> pair = runConcurrently(List.of(
                    () -> postJson("/api/invoices/" + sr.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}"),
                    () -> postJson("/api/invoices/" + sr.invoiceId() + action, "")));
            assertTrue(pair.stream().noneMatch(r -> r.status() >= 500));
            boolean gwWon = pair.get(0).status() == 201;
            boolean manualWon = pair.get(1).status() == 200;
            assertTrue(gwWon ^ manualWon);
            assertTrue(jdbc.sql("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = :id "
                    + "AND event_type = 'INVOICE_PAID'").param("id", sr.invoiceId()).query(Long.class).single() <= 1L);
        }
    }

    @Test
    @DisplayName("AC-42: удержание строки счёта FOR UPDATE дольше таймаута блокировки возвращает 409 без вызова шлюза")
    @Tag("risk-infra-errors")
    void returns409WhenInvoiceRowLockTimesOut() throws Exception {
        SeededInvoice seeded = seedStandardInvoice();
        GATEWAY_CALLS.clear();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(1);
        ExecutorService holder = Executors.newSingleThreadExecutor();
        try {
            holder.submit(() -> new TransactionTemplate(txManager).executeWithoutResult(status -> {
                jdbc.sql("SELECT id FROM invoices WHERE id = :id FOR UPDATE")
                        .param("id", seeded.invoiceId()).query(String.class).single();
                locked.countDown();
                try {
                    done.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                }
            }));
            assertTrue(locked.await(3, TimeUnit.SECONDS));
            ApiReply conflict = postJson("/api/invoices/" + seeded.invoiceId() + "/payments",
                    "{\"idempotencyKey\":\"pay-lock\"}");
            assertEquals(409, conflict.status());
            assertEquals("CONCURRENT_MODIFICATION", conflict.json().get("error").asString());
            assertEquals("transaction", conflict.json().get("detail").asString());
            assertTrue(GATEWAY_CALLS.isEmpty());
            assertEquals(0, getJson("/api/invoices/" + seeded.invoiceId() + "/payments").json().size());
        } finally {
            done.countDown();
            holder.shutdownNow();
        }
    }
}

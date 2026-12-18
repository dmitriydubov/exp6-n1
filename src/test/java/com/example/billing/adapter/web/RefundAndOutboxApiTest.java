package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.config.PaymentServiceConfiguration;
import java.io.InputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;

@Tag("no-mutate")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PaymentIntegrationBase.IntegrationTestConfig.class)
class RefundAndOutboxApiTest extends PaymentIntegrationBase {

    @Test
    @DisplayName("AC-23, AC-24, AC-25, AC-26, AC-27: частичные и полные возвраты, повторы, отказы и порядок списка")
    @Tag("risk-money")
    @Tag("risk-replay")
    @Tag("risk-order")
    @Tag("risk-storage")
    @Tag("risk-input-cost")
    @Tag("risk-state")
    void exercisesRefundLifecycleValidationReplaysAndOrdering() throws Exception {
        SeededInvoice seeded = seedStandardInvoice();
        String payId = postJson("/api/invoices/" + seeded.invoiceId() + "/payments",
                "{\"idempotencyKey\":\"pay-1\"}").json().get("id").asString();
        assertEquals(0, getJson("/api/payments/" + payId + "/refunds").json().size());

        GATEWAY_CALLS.clear();
        txSpyState.reset();
        ApiReply r1 = postJson("/api/payments/" + payId + "/refunds",
                "{\"idempotencyKey\":\"ref-1\",\"amount\":\"30.00\"}");
        assertEquals(201, r1.status());
        assertEquals("SUCCEEDED", r1.json().get("status").asString());
        assertEquals("re_1", r1.json().get("gatewayRefundId").asString());
        assertFalse(r1.json().get("replayed").asBoolean());
        assertTrue(txSpyState.sawGatewayInvocation.get());
        assertFalse(txSpyState.sawActiveTransaction.get());

        assertEquals(1, GATEWAY_CALLS.size());
        assertEquals(r1.json().get("id").asString(), GATEWAY_CALLS.get(0).idemKey());
        assertEquals("PARTIALLY_REFUNDED", getJson("/api/payments/" + payId).json().get("status").asString());
        assertEquals("30.00", getJson("/api/payments/" + payId).json().get("refundedAmount").asString());
        assertEquals("PAID", getJson("/api/invoices/" + seeded.invoiceId()).json().get("status").asString());

        ApiReply replay = postJson("/api/payments/" + payId + "/refunds",
                "{\"idempotencyKey\":\"ref-1\",\"amount\":\"30\"}");
        assertEquals(200, replay.status());
        assertTrue(replay.json().get("replayed").asBoolean());
        assertEquals(409, postJson("/api/payments/" + payId + "/refunds",
                "{\"idempotencyKey\":\"ref-1\",\"amount\":\"31.00\"}").status());

        long t0 = System.nanoTime();
        assertEquals(400, postJson("/api/payments/" + payId + "/refunds",
                "{\"idempotencyKey\":\"ref-bad\",\"amount\":\"1E+20000000\"}").status());
        assertTrue((System.nanoTime() - t0) / 1_000_000L < 1000L);
        assertEquals(404, postJson("/api/payments/unknown-pay/refunds",
                "{\"idempotencyKey\":\"rk\",\"amount\":\"1.00\"}").status());

        gatewayResponder = call -> new StubReply(201, "{\"refundId\":\"re_f\",\"status\":\"FAILED\"}");
        ApiReply rf = postJson("/api/payments/" + payId + "/refunds",
                "{\"idempotencyKey\":\"ref-fail\",\"amount\":\"10.00\"}");
        assertEquals(201, rf.status());
        assertEquals("FAILED", rf.json().get("status").asString());

        AtomicInteger n = new AtomicInteger();
        gatewayResponder = call -> n.incrementAndGet() == 1
                ? new StubReply(503, "{}")
                : PaymentIntegrationBase.defaultStubResponse(call);
        ApiReply r2 = postJson("/api/payments/" + payId + "/refunds",
                "{\"idempotencyKey\":\"ref-2\",\"amount\":\"90.50\"}");
        assertEquals(201, r2.status());
        assertEquals("REFUNDED", getJson("/api/payments/" + payId).json().get("status").asString());
        assertEquals(422, postJson("/api/payments/" + payId + "/refunds",
                "{\"idempotencyKey\":\"ref-3\",\"amount\":\"0.01\"}").status());
        assertEquals(200, postJson("/api/payments/" + payId + "/refunds",
                "{\"idempotencyKey\":\"ref-1\",\"amount\":\"30.00\"}").status());

        ApiReply list = getJson("/api/payments/" + payId + "/refunds");
        assertEquals(List.of(r1.json().get("id").asString(), rf.json().get("id").asString(),
                        r2.json().get("id").asString()),
                List.of(list.json().get(0).get("id").asString(), list.json().get(1).get("id").asString(),
                        list.json().get(2).get("id").asString()));
        assertEquals(404, getJson("/api/payments/unknown-pay/refunds").status());
    }

    @Test
    @DisplayName("AC-30, AC-31, AC-32, AC-34, AC-40: фоновая публикация outbox, схема, Flyway и прежний контракт")
    @Tag("risk-order")
    @Tag("risk-contract")
    void verifiesOutboxPublishingSchemaMetadataFlywayHistoryAndExistingContract() throws Exception {
        List<Map<String, Object>> flyway = jdbc.sql(
                "SELECT version, success FROM flyway_schema_history WHERE version IS NOT NULL ORDER BY installed_rank")
                .query().listOfRows();
        assertEquals(2, flyway.size());
        assertEquals("1", flyway.get(0).get("version"));
        assertEquals(Boolean.TRUE, flyway.get(0).get("success"));
        assertEquals("2", flyway.get(1).get("version"));
        assertEquals(Boolean.TRUE, flyway.get(1).get("success"));
        assertNull(getClass().getClassLoader().getResource("schema.sql"));

        Properties props = new Properties();
        try (InputStream in = getClass().getClassLoader().getResourceAsStream("application.properties")) {
            props.load(in);
        }
        assertEquals("never", props.getProperty("spring.sql.init.mode"));
        assertEquals("${BILLING_GATEWAY_WEBHOOK_SECRET:local-dev-secret}",
                props.getProperty("billing.gateway.webhook-secret"));
        assertEquals("PT1S", props.getProperty("billing.outbox.publish-interval"));

        SeededInvoice sOk = seedStandardInvoice();
        String payOk = postJson("/api/invoices/" + sOk.invoiceId() + "/payments", "{\"idempotencyKey\":\"p-ok\"}")
                .json().get("id").asString();
        SeededInvoice sFail = seedStandardInvoice();
        gatewayResponder = call -> new StubReply(422, "{}");
        postJson("/api/invoices/" + sFail.invoiceId() + "/payments", "{\"idempotencyKey\":\"p-fail\"}");
        gatewayResponder = PaymentIntegrationBase::defaultStubResponse;
        postJson("/api/payments/" + payOk + "/refunds", "{\"idempotencyKey\":\"r-ok\",\"amount\":\"30.00\"}");

        Awaitility.await().atMost(Duration.ofSeconds(5)).until(() ->
                jdbc.sql("SELECT COUNT(*) FROM outbox_events WHERE published_at IS NULL")
                        .query(Long.class).single() == 0L);

        List<Map<String, Object>> events = jdbc.sql("SELECT seq, event_type, payload FROM outbox_events ORDER BY seq")
                .query().listOfRows();
        assertEquals(3, events.size());
        assertTrue(((Number) events.get(0).get("seq")).longValue() < ((Number) events.get(1).get("seq")).longValue());
        assertTrue(((Number) events.get(1).get("seq")).longValue() < ((Number) events.get(2).get("seq")).longValue());
        assertEquals(Set.of("invoiceId", "accountId", "subscriptionId", "paymentId", "amount", "paidAt"),
                fieldNames(JSON.readTree((String) events.get(0).get("payload"))));
        assertEquals(Set.of("paymentId", "invoiceId", "reason"),
                fieldNames(JSON.readTree((String) events.get(1).get("payload"))));
        assertEquals(Set.of("paymentId", "refundId", "amount", "refundedTotal"),
                fieldNames(JSON.readTree((String) events.get(2).get("payload"))));

        List<Map<String, Object>> cols = jdbc.sql(
                "SELECT LOWER(column_name) AS col, character_maximum_length AS len, UPPER(is_nullable) AS nul "
                        + "FROM information_schema.columns WHERE LOWER(table_name) = 'outbox_events'")
                .query().listOfRows();
        assertEquals(8, cols.size());
        Map<String, Object> payloadCol = cols.stream()
                .filter(c -> "payload".equals(c.get("col"))).findFirst().orElseThrow();
        assertEquals(4000L, ((Number) payloadCol.get("len")).longValue());
        Map<String, Object> pubCol = cols.stream()
                .filter(c -> "published_at".equals(c.get("col"))).findFirst().orElseThrow();
        assertEquals("YES", pubCol.get("nul"));
        assertTrue(PaymentServiceConfiguration.class.getDeclaredMethods().length >= 5);
    }

    private static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new java.util.LinkedHashSet<>();
        node.propertyNames().forEach(names::add);
        return names;
    }
}

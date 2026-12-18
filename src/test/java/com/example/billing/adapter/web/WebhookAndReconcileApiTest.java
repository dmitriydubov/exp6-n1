package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@Tag("no-mutate")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PaymentIntegrationBase.IntegrationTestConfig.class)
class WebhookAndReconcileApiTest extends PaymentIntegrationBase {

    @Test
    @DisplayName("AC-14, AC-15, AC-16: проверка подписи, вектора и тела вебхука по сырым байтам до разбора")
    @Tag("risk-input-cost")
    @Tag("risk-time")
    @Tag("risk-storage")
    void validatesWebhookSignaturesRawBytesAndJsonFields() throws Exception {
        SeededInvoice seeded = seedStandardInvoice();
        gatewayResponder = call -> new StubReply(201,
                "{\"chargeId\":\"ch_p\",\"status\":\"PENDING\",\"declineCode\":null}");
        String payId = postJson("/api/invoices/" + seeded.invoiceId() + "/payments",
                "{\"idempotencyKey\":\"pay-1\"}").json().get("id").asString();

        assertEquals(401, postRaw("/api/payment-gateway/webhooks", Map.of(),
                "not-json".getBytes(StandardCharsets.UTF_8)).status());
        long tStart = System.nanoTime();
        ApiReply longHdr = postRaw("/api/payment-gateway/webhooks",
                Map.of("Gateway-Signature", "x".repeat(4000)), "{}".getBytes(StandardCharsets.UTF_8));
        assertEquals(401, longHdr.status());
        assertTrue((System.nanoTime() - tStart) / 1_000_000L < 1000L);
        assertEquals("Gateway-Signature", longHdr.json().get("detail").asString());

        for (String staleT : List.of("1804679699", "1804680301", "999999999999999999")) {
            ApiReply stale = postRaw("/api/payment-gateway/webhooks",
                    Map.of("Gateway-Signature", "t=" + staleT + ",v1=bad"), "{}".getBytes(StandardCharsets.UTF_8));
            assertEquals(401, stale.status());
            assertEquals("STALE_SIGNATURE", stale.json().get("error").asString());
            assertEquals("t", stale.json().get("detail").asString());
        }

        byte[] vectorBody = ("{\"eventId\":\"evt_1\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_1\","
                + "\"merchantReference\":\"pay-1\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":null}")
                .getBytes(StandardCharsets.UTF_8);
        String vectorSig = "d453ef16060432e0a868a51533d1470ffe5ead7d75d6c9288fefd477a508e01e";
        assertEquals(200, postRaw("/api/payment-gateway/webhooks",
                Map.of("Gateway-Signature", "t=1804680000,v1=" + vectorSig), vectorBody).status());
        assertEquals(401, postRaw("/api/payment-gateway/webhooks",
                Map.of("Gateway-Signature", "t=1804680000,v1=e" + vectorSig.substring(1)), vectorBody).status());

        for (byte[] badJson : List.of(new byte[0], "[]".getBytes(StandardCharsets.UTF_8),
                ("{\"eventId\":\"" + "e".repeat(201) + "\",\"type\":\"charge.succeeded\",\"chargeId\":\"c\","
                        + "\"merchantReference\":\"m\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}")
                        .getBytes(StandardCharsets.UTF_8))) {
            assertEquals(400, postSignedWebhook(DEFAULT_SECRET, "1804679700", badJson).status());
        }

        String prettyBody = "{\n  \"declineCode\" : null,\n  \"occurredAt\" : \"2027-03-10T11:59:00Z\",\n"
                + "  \"merchantReference\" : \"" + payId + "\",\n  \"chargeId\" : \"ch_pretty\",\n"
                + "  \"type\" : \"charge.succeeded\",\n  \"eventId\" : \"evt_pretty\"\n}";
        String compactBody = prettyBody.replaceAll("\\s+", "");
        ApiReply wrongRaw = postRaw("/api/payment-gateway/webhooks",
                Map.of("Gateway-Signature", "t=1804680300,v1=" + new com.example.billing.application
                        .WebhookSignatureVerifier(DEFAULT_SECRET, java.time.Duration.ofMinutes(5), testClock)
                        .computeHex("1804680300", compactBody.getBytes(StandardCharsets.UTF_8))),
                prettyBody.getBytes(StandardCharsets.UTF_8));
        assertEquals(401, wrongRaw.status());
        assertEquals("v1", wrongRaw.json().get("detail").asString());

        ApiReply applied = postSignedWebhook(DEFAULT_SECRET, "1804680300", prettyBody.getBytes(StandardCharsets.UTF_8));
        assertEquals(200, applied.status());
        assertEquals("APPLIED", applied.json().get("outcome").asString());
    }

    @Test
    @DisplayName("AC-17, AC-18: применение charge.succeeded и charge.declined, дедупликация и ALREADY_FINAL")
    @Tag("risk-replay")
    @Tag("risk-state")
    @Tag("risk-storage")
    void appliesWebhookOutcomesAndDeduplicatesAcrossUnknownAndFinalPayments() throws Exception {
        SeededInvoice s1 = seedStandardInvoice();
        SeededInvoice s2 = seedStandardInvoice();
        gatewayResponder = call -> new StubReply(201,
                "{\"chargeId\":\"ch_0\",\"status\":\"PENDING\",\"declineCode\":null}");
        String p1 = postJson("/api/invoices/" + s1.invoiceId() + "/payments", "{\"idempotencyKey\":\"k1\"}")
                .json().get("id").asString();
        String p2 = postJson("/api/invoices/" + s2.invoiceId() + "/payments", "{\"idempotencyKey\":\"k2\"}")
                .json().get("id").asString();

        byte[] succ = ("{\"eventId\":\"evt_s\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_9\","
                + "\"merchantReference\":\"" + p1 + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":null}")
                .getBytes(StandardCharsets.UTF_8);
        assertEquals("APPLIED", postSignedWebhook(DEFAULT_SECRET, "1804680000", succ).json().get("outcome").asString());
        assertEquals("2027-03-10T11:59:00Z", getJson("/api/invoices/" + s1.invoiceId()).json().get("paidAt").asString());
        assertEquals("DUPLICATE", postSignedWebhook(DEFAULT_SECRET, "1804680000", succ).json().get("outcome").asString());

        byte[] decl = ("{\"eventId\":\"evt_d\",\"type\":\"charge.declined\",\"chargeId\":\"ch_8\","
                + "\"merchantReference\":\"" + p2 + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\","
                + "\"declineCode\":\"card_declined\"}").getBytes(StandardCharsets.UTF_8);
        assertEquals("APPLIED", postSignedWebhook(DEFAULT_SECRET, "1804680000", decl).json().get("outcome").asString());
        assertEquals("DECLINED:card_declined", getJson("/api/payments/" + p2).json().get("failureReason").asString());

        byte[] unk = ("{\"eventId\":\"evt_u\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_u\","
                + "\"merchantReference\":\"unknown-1\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}")
                .getBytes(StandardCharsets.UTF_8);
        assertEquals("UNKNOWN_PAYMENT", postSignedWebhook(DEFAULT_SECRET, "1804680000", unk).json().get("outcome").asString());
        assertEquals("DUPLICATE", postSignedWebhook(DEFAULT_SECRET, "1804680000", unk).json().get("outcome").asString());

        byte[] fin = ("{\"eventId\":\"evt_f\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_f\","
                + "\"merchantReference\":\"" + p2 + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}")
                .getBytes(StandardCharsets.UTF_8);
        assertEquals("ALREADY_FINAL", postSignedWebhook(DEFAULT_SECRET, "1804680000", fin).json().get("outcome").asString());
        assertEquals("DUPLICATE", postSignedWebhook(DEFAULT_SECRET, "1804680000", fin).json().get("outcome").asString());
    }

    @Test
    @DisplayName("AC-20, AC-21: сверка зависших платежей и возвратов по границе времени и ответам GET шлюза")
    @Tag("risk-time")
    @Tag("risk-order")
    @Tag("risk-infra-errors")
    @Tag("risk-storage")
    void reconcilesStuckPaymentsAndRefundsOverHttp() throws Exception {
        SeededInvoice sPaid = seedStandardInvoice();
        String paidPayId = postJson("/api/invoices/" + sPaid.invoiceId() + "/payments", "{\"idempotencyKey\":\"ok\"}")
                .json().get("id").asString();

        SeededInvoice s1 = seedStandardInvoice();
        SeededInvoice s2 = seedStandardInvoice();
        gatewayResponder = call -> new StubReply(503, "{}");
        String pendPay1 = postJson("/api/invoices/" + s1.invoiceId() + "/payments", "{\"idempotencyKey\":\"p1\"}")
                .json().get("id").asString();
        String pendPay2 = postJson("/api/invoices/" + s2.invoiceId() + "/payments", "{\"idempotencyKey\":\"p2\"}")
                .json().get("id").asString();
        String pendRef = postJson("/api/payments/" + paidPayId + "/refunds",
                "{\"idempotencyKey\":\"r1\",\"amount\":\"25.00\"}").json().get("id").asString();

        testClock.setInstant(Instant.parse("2027-03-10T12:14:59Z"));
        GATEWAY_CALLS.clear();
        ApiReply tooEarly = postJson("/api/payments/reconcile", "");
        assertEquals(0, tooEarly.json().get("checked").asInt());
        assertTrue(GATEWAY_CALLS.isEmpty());

        testClock.setInstant(Instant.parse("2027-03-10T12:15:00Z"));
        txSpyState.reset();
        gatewayResponder = call -> {
            if (call.pathAndQuery().endsWith(pendPay1)) {
                return new StubReply(200, "{\"chargeId\":\"ch_7\",\"status\":\"SUCCEEDED\",\"declineCode\":null}");
            }
            if (call.pathAndQuery().endsWith(pendPay2)) {
                return new StubReply(503, "{}");
            }
            return new StubReply(200, "{\"refundId\":\"re_7\",\"status\":\"SUCCEEDED\"}");
        };
        ApiReply rec1 = postJson("/api/payments/reconcile", "");
        assertEquals(3, rec1.json().get("checked").asInt());
        assertEquals(2, rec1.json().get("succeeded").asInt());
        assertEquals(1, rec1.json().get("stillPending").asInt());
        assertTrue(txSpyState.sawGatewayInvocation.get());
        assertFalse(txSpyState.sawActiveTransaction.get());

        gatewayResponder = call -> new StubReply(404, "{}");
        ApiReply rec2 = postJson("/api/payments/reconcile", "");
        assertEquals(1, rec2.json().get("failed").asInt());
        assertEquals("NOT_CHARGED", getJson("/api/payments/" + pendPay2).json().get("failureReason").asString());
        assertEquals("SUCCEEDED", getJson("/api/payments/" + paidPayId + "/refunds").json().get(0).get("status").asString());
        assertEquals(pendRef, getJson("/api/payments/" + paidPayId + "/refunds").json().get(0).get("id").asString());
    }
}

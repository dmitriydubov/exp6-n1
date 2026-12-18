package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;

@Tag("no-mutate")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PaymentIntegrationBase.IntegrationTestConfig.class)
class PaymentFlowApiTest extends PaymentIntegrationBase {

    @Test
    @DisplayName("AC-1, AC-3: успешное списание со строкой outbox и аудитом; статус PENDING 202 без побочных записей")
    @Tag("risk-storage")
    @Tag("risk-atomicity")
    void createsSucceededAndPendingPaymentsEndToEnd() throws Exception {
        SeededInvoice seeded = seedStandardInvoice();
        ApiReply created = postJson("/api/invoices/" + seeded.invoiceId() + "/payments",
                "{\"idempotencyKey\":\"pay-1\"}");
        assertEquals(201, created.status());
        JsonNode p = created.json();
        String payId = p.get("id").asString();
        assertEquals(seeded.invoiceId(), p.get("invoiceId").asString());
        assertEquals(seeded.accountId(), p.get("accountId").asString());
        assertEquals("120.50", p.get("amount").asString());
        assertEquals("0.00", p.get("refundedAmount").asString());
        assertEquals("SUCCEEDED", p.get("status").asString());
        assertEquals("ch_1", p.get("chargeId").asString());
        assertTrue(p.get("failureReason").isNull());
        assertEquals(1, p.get("attempts").asInt());
        assertEquals("2027-03-10T12:00:00Z", p.get("createdAt").asString());
        assertEquals("2027-03-10T12:00:00Z", p.get("updatedAt").asString());
        assertFalse(p.get("replayed").asBoolean());

        assertEquals(1, GATEWAY_CALLS.size());
        RecordedGatewayCall gw = GATEWAY_CALLS.get(0);
        assertEquals("POST", gw.method());
        assertEquals("/v1/charges", gw.pathAndQuery());
        assertTrue(gw.contentType().startsWith("application/json"));
        assertEquals(payId, gw.idemKey());
        JsonNode gwBody = JSON.readTree(gw.body());
        assertEquals(payId, gwBody.get("merchantReference").asString());
        assertEquals("120.50", gwBody.get("amount").asString());
        assertEquals("USD", gwBody.get("currency").asString());
        assertEquals("Invoice " + seeded.invoiceId(), gwBody.get("description").asString());

        ApiReply invView = getJson("/api/invoices/" + seeded.invoiceId());
        assertEquals("PAID", invView.json().get("status").asString());
        assertEquals("2027-03-10T12:00:00Z", invView.json().get("paidAt").asString());

        Map<String, Object> ob = jdbc.sql("SELECT aggregate_type, aggregate_id, event_type, payload "
                        + "FROM outbox_events").query().singleRow();
        assertEquals("INVOICE", ob.get("aggregate_type"));
        assertEquals(seeded.invoiceId(), ob.get("aggregate_id"));
        assertEquals("INVOICE_PAID", ob.get("event_type"));
        JsonNode obJson = JSON.readTree((String) ob.get("payload"));
        assertEquals(seeded.subscriptionId(), obJson.get("subscriptionId").asString());
        assertEquals(payId, obJson.get("paymentId").asString());
        assertEquals("120.50", obJson.get("amount").asString());
        assertEquals("PAYMENT_SUCCEEDED", getJson("/api/audit-events?entityType=PAYMENT&entityId=" + payId)
                .json().get(0).get("eventType").asString());

        SeededInvoice s2 = seedStandardInvoice();
        gatewayResponder = call -> new StubReply(201,
                "{\"chargeId\":\"ch_2\",\"status\":\"PENDING\",\"declineCode\":null}");
        ApiReply pend = postJson("/api/invoices/" + s2.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}");
        assertEquals(202, pend.status());
        assertEquals("PENDING", pend.json().get("status").asString());
        assertEquals("ch_2", pend.json().get("chargeId").asString());
        assertEquals("OPEN", getJson("/api/invoices/" + s2.invoiceId()).json().get("status").asString());
        assertEquals(1L, jdbc.sql("SELECT COUNT(*) FROM outbox_events").query(Long.class).single());
    }

    @Test
    @DisplayName("AC-4, AC-5, AC-6, AC-7: отклонённый платёж, 422 без повторов, повторы на 503/429 и исчерпание")
    @Tag("risk-infra-errors")
    @Tag("risk-storage")
    void handlesDeclinedRejectedTransientRetriesAndExhaustion() throws Exception {
        SeededInvoice seeded = seedStandardInvoice();
        gatewayResponder = call -> new StubReply(201,
                "{\"chargeId\":\"ch_3\",\"status\":\"DECLINED\",\"declineCode\":\"insufficient_funds\"}");
        ApiReply p1 = postJson("/api/invoices/" + seeded.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}");
        assertEquals(201, p1.status());
        assertEquals("FAILED", p1.json().get("status").asString());
        assertEquals("DECLINED:insufficient_funds", p1.json().get("failureReason").asString());
        assertEquals("OPEN", getJson("/api/invoices/" + seeded.invoiceId()).json().get("status").asString());

        gatewayResponder = PaymentIntegrationBase::defaultStubResponse;
        ApiReply p2 = postJson("/api/invoices/" + seeded.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-2\"}");
        assertEquals(201, p2.status());
        assertEquals("SUCCEEDED", p2.json().get("status").asString());

        SeededInvoice sRej = seedStandardInvoice();
        GATEWAY_CALLS.clear();
        gatewayResponder = call -> new StubReply(422, "{\"error\":\"bad\"}");
        ApiReply rej = postJson("/api/invoices/" + sRej.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-r\"}");
        assertEquals(201, rej.status());
        assertEquals(1, GATEWAY_CALLS.size());
        assertEquals("GATEWAY_REJECTED:422", rej.json().get("failureReason").asString());

        SeededInvoice sRetry = seedStandardInvoice();
        GATEWAY_CALLS.clear();
        AtomicInteger n = new AtomicInteger();
        gatewayResponder = call -> switch (n.incrementAndGet()) {
            case 1 -> new StubReply(503, "{}");
            case 2 -> new StubReply(429, "{}");
            default -> PaymentIntegrationBase.defaultStubResponse(call);
        };
        ApiReply retried = postJson("/api/invoices/" + sRetry.invoiceId() + "/payments", "{\"idempotencyKey\":\"pr\"}");
        assertEquals(201, retried.status());
        assertEquals(3, retried.json().get("attempts").asInt());
        assertEquals(1L, GATEWAY_CALLS.stream().map(RecordedGatewayCall::idemKey).distinct().count());
        assertEquals(1L, GATEWAY_CALLS.stream().map(RecordedGatewayCall::body).distinct().count());

        SeededInvoice sExh = seedStandardInvoice();
        GATEWAY_CALLS.clear();
        gatewayResponder = call -> new StubReply(503, "{}");
        ApiReply exh = postJson("/api/invoices/" + sExh.invoiceId() + "/payments", "{\"idempotencyKey\":\"pe\"}");
        assertEquals(202, exh.status());
        assertEquals("PENDING", exh.json().get("status").asString());
        assertTrue(exh.json().get("chargeId").isNull());
        assertEquals(3, exh.json().get("attempts").asInt());
        assertEquals(3, GATEWAY_CALLS.size());
    }

    @Test
    @DisplayName("AC-9, AC-35: вызов шлюза вне транзакции БД и видимость PENDING при зависшем списании")
    @Tag("risk-race")
    void executesGatewayOutsideTransactionAndExposesPendingStateWhileInFlight() throws Exception {
        SeededInvoice seeded = seedStandardInvoice();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        gatewayResponder = call -> {
            entered.countDown();
            release.await(5, TimeUnit.SECONDS);
            return PaymentIntegrationBase.defaultStubResponse(call);
        };

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<ApiReply> inFlight = pool.submit(() -> postJson(
                    "/api/invoices/" + seeded.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}"));
            assertTrue(entered.await(3, TimeUnit.SECONDS));

            ApiReply list = getJson("/api/invoices/" + seeded.invoiceId() + "/payments");
            assertEquals(1, list.json().size());
            String payId = list.json().get(0).get("id").asString();
            assertEquals("PENDING", list.json().get(0).get("status").asString());
            assertEquals(0, list.json().get(0).get("attempts").asInt());
            assertTrue(list.json().get(0).get("chargeId").isNull());

            ApiReply manualPay = postJson("/api/invoices/" + seeded.invoiceId() + "/pay", "");
            assertEquals(409, manualPay.status());
            assertEquals("PAYMENT_IN_PROGRESS", manualPay.json().get("error").asString());
            assertEquals(payId, manualPay.json().get("detail").asString());

            ApiReply pay2 = postJson("/api/invoices/" + seeded.invoiceId() + "/payments",
                    "{\"idempotencyKey\":\"pay-2\"}");
            assertEquals(409, pay2.status());

            ApiReply replay1 = postJson("/api/invoices/" + seeded.invoiceId() + "/payments",
                    "{\"idempotencyKey\":\"pay-1\"}");
            assertEquals(200, replay1.status());
            assertTrue(replay1.json().get("replayed").asBoolean());
            assertEquals("PENDING", replay1.json().get("status").asString());
            assertEquals(1, GATEWAY_CALLS.size());

            release.countDown();
            ApiReply finished = inFlight.get(5, TimeUnit.SECONDS);
            assertEquals(201, finished.status());
            assertEquals("SUCCEEDED", finished.json().get("status").asString());
            assertTrue(txSpyState.sawGatewayInvocation.get());
            assertFalse(txSpyState.sawActiveTransaction.get());
        } finally {
            release.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("AC-10, AC-11, AC-12, AC-13: повторы, коды валидации, чтение в порядке seq и ручные pay/void")
    @Tag("risk-replay")
    @Tag("risk-order")
    @Tag("risk-storage")
    @Tag("risk-state")
    @Tag("risk-contract")
    void verifiesPaymentReplaysErrorsOrderingAndManualInvoiceTransitions() throws Exception {
        SeededInvoice seeded = seedStandardInvoice();
        assertEquals(400, postJson("/api/invoices/bad%20id/payments", "{}").status());
        assertEquals(400, postJson("/api/invoices/" + seeded.invoiceId() + "/payments", "not-json").status());
        assertEquals(404, postJson("/api/invoices/unknown-inv/payments", "{\"idempotencyKey\":\"k1\"}").status());

        assertEquals(0, getJson("/api/invoices/" + seeded.invoiceId() + "/payments").json().size());
        gatewayResponder = call -> new StubReply(201,
                "{\"chargeId\":\"ch_d\",\"status\":\"DECLINED\",\"declineCode\":null}");
        ApiReply p1 = postJson("/api/invoices/" + seeded.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-1\"}");
        assertEquals("DECLINED:", p1.json().get("failureReason").asString());

        gatewayResponder = PaymentIntegrationBase::defaultStubResponse;
        ApiReply p2 = postJson("/api/invoices/" + seeded.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-2\"}");
        assertEquals(201, p2.status());

        ApiReply replay = postJson("/api/invoices/" + seeded.invoiceId() + "/payments",
                "{\"idempotencyKey\":\" pay-1 \"}");
        assertEquals(200, replay.status());
        assertTrue(replay.json().get("replayed").asBoolean());
        assertEquals(422, postJson("/api/invoices/" + seeded.invoiceId() + "/payments",
                "{\"idempotencyKey\":\"pay-3\"}").status());

        ApiReply list = getJson("/api/invoices/" + seeded.invoiceId() + "/payments");
        assertEquals(List.of(p1.json().get("id").asString(), p2.json().get("id").asString()),
                List.of(list.json().get(0).get("id").asString(), list.json().get(1).get("id").asString()));
        assertFalse(getJson("/api/payments/" + p2.json().get("id").asString()).json().get("replayed").asBoolean());
        assertEquals(404, getJson("/api/payments/unknown-pay").status());
        assertEquals(404, getJson("/api/invoices/unknown-inv/payments").status());
        assertEquals(400, getJson("/api/payments/bad%20id").status());
        assertEquals(400, getJson("/api/invoices/bad%20id/payments").status());

        SeededInvoice sVoid = seedStandardInvoice();
        gatewayResponder = call -> new StubReply(201,
                "{\"chargeId\":\"ch_p\",\"status\":\"PENDING\",\"declineCode\":null}");
        postJson("/api/invoices/" + sVoid.invoiceId() + "/payments", "{\"idempotencyKey\":\"vp\"}");
        assertEquals(409, postJson("/api/invoices/" + sVoid.invoiceId() + "/void", "").status());

        SeededInvoice sManual = seedStandardInvoice();
        assertEquals(200, postJson("/api/invoices/" + sManual.invoiceId() + "/void", "").status());
    }
}

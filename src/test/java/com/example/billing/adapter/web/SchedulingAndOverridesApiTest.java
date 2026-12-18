package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;

@Tag("no-mutate")
class SchedulingAndOverridesApiTest {

    @Nested
    @SpringBootTest(
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = {
                    "billing.payments.reconcile-interval=PT0.2S",
                    "billing.payments.stuck-after=PT1M"
            }
    )
    @Import(PaymentIntegrationBase.IntegrationTestConfig.class)
    class FastScheduledReconcileTest extends PaymentIntegrationBase {

        @Test
        @DisplayName("AC-22: фоновая задача сверки по расписанию закрывает зависший платёж без ручного вызова")
        @Tag("risk-time")
        void automaticallyReconcilesStuckPaymentOnSchedule() throws Exception {
            SeededInvoice seeded = seedStandardInvoice();
            gatewayResponder = call -> "POST".equals(call.method())
                    ? new StubReply(503, "{}")
                    : PaymentIntegrationBase.defaultStubResponse(call);
            String payId = postJson("/api/invoices/" + seeded.invoiceId() + "/payments",
                    "{\"idempotencyKey\":\"pay-sched\"}").json().get("id").asString();
            assertEquals("PENDING", getJson("/api/payments/" + payId).json().get("status").asString());

            testClock.setInstant(T0.plus(Duration.ofMinutes(2)));
            Awaitility.await().atMost(Duration.ofSeconds(5)).until(() ->
                    "SUCCEEDED".equals(getJson("/api/payments/" + payId).json().get("status").asString())
                            && "PAID".equals(getJson("/api/invoices/" + seeded.invoiceId())
                            .json().get("status").asString()));
        }
    }

    @Nested
    @SpringBootTest(
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = {
                    "billing.gateway.read-timeout=PT0.3S",
                    "billing.gateway.signature-tolerance=PT1M",
                    "billing.payments.reconcile-interval=PT1H",
                    "billing.payments.stuck-after=PT1M"
            }
    )
    @Import(PaymentIntegrationBase.IntegrationTestConfig.class)
    class ReadTimeoutToleranceAndInitialDelayTest extends PaymentIntegrationBase {

        @Test
        @DisplayName("AC-6, AC-22, AC-33: read-timeout PT0.3S с повтором, окно подписи PT1M и отсутствие GET при PT1H")
        @Tag("risk-infra-errors")
        @Tag("risk-time")
        void retriesAfterReadTimeoutEnforcesOneMinuteToleranceAndSkipsImmediateScheduledRun() throws Exception {
            SeededInvoice seeded = seedStandardInvoice();
            AtomicInteger calls = new AtomicInteger();
            gatewayResponder = call -> calls.incrementAndGet() == 1
                    ? new StubReply(201, "{\"chargeId\":\"ch_slow\",\"status\":\"SUCCEEDED\"}", 1000L)
                    : PaymentIntegrationBase.defaultStubResponse(call);
            ApiReply retried = postJson("/api/invoices/" + seeded.invoiceId() + "/payments",
                    "{\"idempotencyKey\":\"pay-to\"}");
            assertEquals(201, retried.status());
            assertEquals(2, retried.json().get("attempts").asInt());

            byte[] wh = ("{\"eventId\":\"evt_tol\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_t\","
                    + "\"merchantReference\":\"m\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}")
                    .getBytes(StandardCharsets.UTF_8);
            String stale61 = String.valueOf(Instant.parse("2027-03-10T11:58:59Z").getEpochSecond());
            ApiReply stale = postSignedWebhook(DEFAULT_SECRET, stale61, wh);
            assertEquals(401, stale.status());
            assertEquals("STALE_SIGNATURE", stale.json().get("error").asString());

            SeededInvoice sStuck = seedStandardInvoice();
            gatewayResponder = call -> new StubReply(503, "{}");
            postJson("/api/invoices/" + sStuck.invoiceId() + "/payments", "{\"idempotencyKey\":\"pay-st\"}");
            GATEWAY_CALLS.clear();
            testClock.setInstant(T0.plus(Duration.ofMinutes(2)));
            Thread.sleep(350L);
            assertTrue(GATEWAY_CALLS.stream().noneMatch(c -> "GET".equals(c.method())));
        }
    }

    @Nested
    @SpringBootTest(
            webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
            properties = "billing.gateway.max-attempts=1"
    )
    @Import(PaymentIntegrationBase.IntegrationTestConfig.class)
    class MaxAttemptsOneTest extends PaymentIntegrationBase {

        @Test
        @DisplayName("AC-7, AC-33: переопределение billing.gateway.max-attempts=1 делает ровно один вызов шлюза")
        @Tag("risk-infra-errors")
        void makesSingleAttemptWhenMaxAttemptsOverriddenToOne() throws Exception {
            SeededInvoice seeded = seedStandardInvoice();
            GATEWAY_CALLS.clear();
            gatewayResponder = call -> new StubReply(503, "{}");
            ApiReply reply = postJson("/api/invoices/" + seeded.invoiceId() + "/payments",
                    "{\"idempotencyKey\":\"pay-one\"}");
            assertEquals(202, reply.status());
            assertEquals(1, reply.json().get("attempts").asInt());
            assertEquals(1, GATEWAY_CALLS.size());
        }
    }
}

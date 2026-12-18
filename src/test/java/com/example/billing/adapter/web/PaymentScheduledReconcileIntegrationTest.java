package com.example.billing.adapter.web;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.billing.adapter.web.PaymentIntegrationTestSupport.GatewayStubServer;
import com.example.billing.adapter.web.PaymentIntegrationTestSupport.MutableClock;
import com.example.billing.adapter.web.PaymentIntegrationTestSupport.StubReply;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Tag("no-mutate")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "billing.gateway.initial-backoff=PT0.01S",
                "billing.payments.stuck-after=PT1M",
                "billing.payments.reconcile-interval=PT0.2S",
                "billing.outbox.publish-interval=PT1H"
        }
)
@Import(PaymentScheduledReconcileIntegrationTest.ClockConfig.class)
class PaymentScheduledReconcileIntegrationTest {

    private static final GatewayStubServer STUB = new GatewayStubServer();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Value("${local.server.port}")
    int port;

    @Autowired
    MutableClock clock;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("billing.gateway.base-url", STUB::baseUrl);
    }

    @TestConfiguration
    static class ClockConfig {
        @Bean
        @Primary
        MutableClock scheduledClock() {
            return new MutableClock();
        }
    }

    @Test
    @DisplayName("AC-22: scheduled reconciliation closes stuck PENDING payment without manual /reconcile")
    @Tag("risk-time")
    void scheduledReconciliationClosesStuckPayment() throws Exception {
        clock.reset();
        STUB.reset();
        String sfx = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        post("/api/plans", "{\"code\":\"SCH_" + sfx + "\",\"name\":\"S\",\"tier\":\"GROWTH\","
                + "\"cycle\":\"MONTHLY\",\"basePrice\":\"60.25\",\"includedUnits\":100,\"overageUnitPrice\":\"0.10\"}");
        String accId = post("/api/accounts", "{\"externalRef\":\"sch-" + sfx + "\",\"name\":\"S\"}").get("id").asString();
        String invId = post("/api/subscriptions", "{\"accountId\":\"" + accId + "\",\"planCode\":\"SCH_"
                + sfx + "\",\"seats\":2,\"startDate\":\"2027-03-01\"}").get("initialInvoice").get("id").asString();

        STUB.enqueueChargePost(StubReply.ok(503, "{}"), StubReply.ok(503, "{}"), StubReply.ok(503, "{}"));
        JsonNode createdPay = post("/api/invoices/" + invId + "/payments", "{\"idempotencyKey\":\"sch-1\"}");
        String payId = createdPay.get("id").asString();
        assertEquals("2027-03-10T12:00:00Z", createdPay.get("createdAt").asString());
        assertEquals("PENDING", get("/api/payments/" + payId).get("status").asString());

        STUB.enqueueChargeGet(StubReply.ok(200, "{\"chargeId\":\"ch_sched\",\"status\":\"SUCCEEDED\",\"declineCode\":null}"));
        clock.set(PaymentIntegrationTestSupport.T0.plus(Duration.ofMinutes(2)));

        await().atMost(Duration.ofSeconds(5)).untilAsserted(() -> {
            assertEquals("SUCCEEDED", get("/api/payments/" + payId).get("status").asString(),
                    "stub requests=" + STUB.requests);
            assertEquals("PAID", get("/api/invoices/" + invId).get("status").asString());
        });
    }

    private JsonNode get(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        return JSON.readTree(resp.body());
    }

    private JsonNode post(String path, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        return JSON.readTree(resp.body());
    }
}

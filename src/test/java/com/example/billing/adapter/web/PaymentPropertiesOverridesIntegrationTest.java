package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.web.PaymentIntegrationTestSupport.GatewayStubServer;
import com.example.billing.adapter.web.PaymentIntegrationTestSupport.MutableClock;
import com.example.billing.adapter.web.PaymentIntegrationTestSupport.StubReply;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;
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
                "billing.gateway.read-timeout=PT0.3S",
                "billing.gateway.max-attempts=2",
                "billing.gateway.initial-backoff=PT0.01S",
                "billing.gateway.signature-tolerance=PT1M",
                "billing.payments.reconcile-interval=PT1H",
                "billing.outbox.publish-interval=PT1H"
        }
)
@Import(PaymentPropertiesOverridesIntegrationTest.ClockConfig.class)
class PaymentPropertiesOverridesIntegrationTest {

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
        MutableClock overrideClock() {
            return new MutableClock();
        }
    }

    @Test
    @DisplayName("AC-6 (timeout), AC-33: verifies application.properties defaults, read-timeout retry, and signature-tolerance")
    @Tag("risk-infra-errors")
    @Tag("risk-time")
    void verifiesDefaultsTimeoutRetryAndSignatureToleranceOverride() throws Exception {
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(Path.of("src/main/resources/application.properties"))) {
            props.load(in);
        }
        assertEquals("never", props.getProperty("spring.sql.init.mode"));
        assertEquals("http://localhost:8099", props.getProperty("billing.gateway.base-url"));
        assertEquals("PT1S", props.getProperty("billing.gateway.connect-timeout"));
        assertEquals("PT2S", props.getProperty("billing.gateway.read-timeout"));
        assertEquals("3", props.getProperty("billing.gateway.max-attempts"));
        assertEquals("PT0.2S", props.getProperty("billing.gateway.initial-backoff"));
        assertEquals("USD", props.getProperty("billing.gateway.currency"));
        assertEquals("${BILLING_GATEWAY_WEBHOOK_SECRET:local-dev-secret}",
                props.getProperty("billing.gateway.webhook-secret"));
        assertEquals("PT5M", props.getProperty("billing.gateway.signature-tolerance"));
        assertEquals("PT15M", props.getProperty("billing.payments.stuck-after"));
        assertEquals("PT1M", props.getProperty("billing.payments.reconcile-interval"));
        assertEquals("PT1S", props.getProperty("billing.outbox.publish-interval"));

        clock.reset();
        STUB.reset();
        String sfx = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        post("/api/plans", "{\"code\":\"OVR_" + sfx + "\",\"name\":\"O\",\"tier\":\"GROWTH\","
                + "\"cycle\":\"MONTHLY\",\"basePrice\":\"60.25\",\"includedUnits\":100,\"overageUnitPrice\":\"0.10\"}");
        String accId = post("/api/accounts", "{\"externalRef\":\"ovr-" + sfx + "\",\"name\":\"O\"}").get("id").asString();
        String invId = post("/api/subscriptions", "{\"accountId\":\"" + accId + "\",\"planCode\":\"OVR_"
                + sfx + "\",\"seats\":2,\"startDate\":\"2027-03-01\"}").get("initialInvoice").get("id").asString();

        STUB.enqueueChargePost(
                new StubReply(201, "{\"chargeId\":\"ch_slow\",\"status\":\"SUCCEEDED\",\"declineCode\":null}", 1000L),
                StubReply.ok(201, "{\"chargeId\":\"ch_fast\",\"status\":\"SUCCEEDED\",\"declineCode\":null}"));
        long start = System.nanoTime();
        JsonNode paid = post("/api/invoices/" + invId + "/payments", "{\"idempotencyKey\":\"to-1\"}");
        long elapsedMs = Duration.ofNanos(System.nanoTime() - start).toMillis();
        assertEquals("SUCCEEDED", paid.get("status").asString());
        assertEquals(2, paid.get("attempts").asInt());
        assertEquals("ch_fast", paid.get("chargeId").asString());
        assertTrue(elapsedMs >= 250L && elapsedMs < 1500L);

        long staleTs = PaymentIntegrationTestSupport.T0.getEpochSecond() - 61L;
        HttpRequest staleReq = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/payment-gateway/webhooks"))
                .header("Gateway-Signature", "t=" + staleTs + ",v1=0000")
                .POST(HttpRequest.BodyPublishers.ofByteArray("{}".getBytes(StandardCharsets.UTF_8)))
                .build();
        HttpResponse<String> staleResp = HTTP.send(staleReq, HttpResponse.BodyHandlers.ofString());
        assertEquals(401, staleResp.statusCode());
        assertEquals("STALE_SIGNATURE", JSON.readTree(staleResp.body()).get("error").asString());
    }

    private JsonNode post(String path, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        return JSON.readTree(HTTP.send(req, HttpResponse.BodyHandlers.ofString()).body());
    }
}

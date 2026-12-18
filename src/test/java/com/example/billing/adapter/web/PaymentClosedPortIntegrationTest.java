package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Tag("no-mutate")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "billing.gateway.connect-timeout=PT0.3S",
                "billing.gateway.initial-backoff=PT0.01S",
                "billing.payments.reconcile-interval=PT1H",
                "billing.outbox.publish-interval=PT1H"
        }
)
class PaymentClosedPortIntegrationTest {

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int CLOSED_PORT = findClosedPort();

    @Value("${local.server.port}")
    int port;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("billing.gateway.base-url", () -> "http://127.0.0.1:" + CLOSED_PORT);
    }

    @Test
    @DisplayName("AC-7: closed gateway port exhausts 3 attempts and leaves payment PENDING with 202")
    @Tag("risk-infra-errors")
    void closedPortLeavesPaymentPendingAfterThreeAttempts() throws Exception {
        String sfx = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        post("/api/plans", "{\"code\":\"CP_" + sfx + "\",\"name\":\"CP\",\"tier\":\"GROWTH\","
                + "\"cycle\":\"MONTHLY\",\"basePrice\":\"60.25\",\"includedUnits\":100,\"overageUnitPrice\":\"0.10\"}");
        String accId = post("/api/accounts", "{\"externalRef\":\"cp-" + sfx + "\",\"name\":\"CP\"}").json.get("id").asString();
        String invId = post("/api/subscriptions", "{\"accountId\":\"" + accId + "\",\"planCode\":\"CP_"
                + sfx + "\",\"seats\":2,\"startDate\":\"2027-03-01\"}").json.get("initialInvoice").get("id").asString();

        Reply res = post("/api/invoices/" + invId + "/payments", "{\"idempotencyKey\":\"cp-1\"}");
        assertEquals(202, res.status);
        assertEquals("PENDING", res.json.get("status").asString());
        assertEquals(3, res.json.get("attempts").asInt());
        assertTrue(res.json.get("chargeId").isNull());
    }

    private Reply post(String path, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        return new Reply(resp.statusCode(), JSON.readTree(resp.body()));
    }

    private record Reply(int status, JsonNode json) {
    }

    private static int findClosedPort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
    }
}

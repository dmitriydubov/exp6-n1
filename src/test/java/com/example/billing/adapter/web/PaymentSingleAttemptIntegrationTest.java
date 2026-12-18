package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.example.billing.adapter.web.PaymentIntegrationTestSupport.GatewayStubServer;
import com.example.billing.adapter.web.PaymentIntegrationTestSupport.StubReply;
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
                "billing.gateway.max-attempts=1",
                "billing.payments.reconcile-interval=PT1H",
                "billing.outbox.publish-interval=PT1H"
        }
)
class PaymentSingleAttemptIntegrationTest {

    private static final GatewayStubServer STUB = new GatewayStubServer();
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Value("${local.server.port}")
    int port;

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("billing.gateway.base-url", STUB::baseUrl);
    }

    @Test
    @DisplayName("AC-7, AC-33: max-attempts=1 performs exactly one gateway call on 503")
    void maxAttemptsOnePerformsSingleCall() throws Exception {
        STUB.reset();
        String sfx = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        post("/api/plans", "{\"code\":\"ONE_" + sfx + "\",\"name\":\"O\",\"tier\":\"GROWTH\","
                + "\"cycle\":\"MONTHLY\",\"basePrice\":\"60.25\",\"includedUnits\":100,\"overageUnitPrice\":\"0.10\"}");
        String accId = post("/api/accounts", "{\"externalRef\":\"one-" + sfx + "\",\"name\":\"O\"}").get("id").asString();
        String invId = post("/api/subscriptions", "{\"accountId\":\"" + accId + "\",\"planCode\":\"ONE_"
                + sfx + "\",\"seats\":2,\"startDate\":\"2027-03-01\"}").get("initialInvoice").get("id").asString();

        STUB.enqueueChargePost(StubReply.ok(503, "{}"));
        JsonNode body = post("/api/invoices/" + invId + "/payments", "{\"idempotencyKey\":\"one-1\"}");
        assertEquals("PENDING", body.get("status").asString());
        assertEquals(1, body.get("attempts").asInt());
        assertEquals(1, STUB.requests.size());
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

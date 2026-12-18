package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.ServerSocket;
import java.net.URI;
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

@Tag("no-mutate")
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "billing.gateway.initial-backoff=PT0.02S"
)
class ClosedPortGatewayApiTest {

    private static final int CLOSED_PORT = findFreeClosedPort();

    @Value("${local.server.port}")
    private int port;

    @DynamicPropertySource
    static void registerClosedGateway(DynamicPropertyRegistry registry) {
        registry.add("billing.gateway.base-url", () -> "http://127.0.0.1:" + CLOSED_PORT);
    }

    @Test
    @DisplayName("AC-7: закрытый порт шлюза даёт 3 попытки соединения и ответ 202 PENDING без chargeId")
    @Tag("risk-infra-errors")
    void returns202PendingWithThreeAttemptsOnClosedPort() throws Exception {
        String code = "CP_" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        send("/api/plans", "{\"code\":\"" + code + "\",\"name\":\"P\",\"tier\":\"GROWTH\","
                + "\"cycle\":\"MONTHLY\",\"basePrice\":\"10.00\",\"includedUnits\":10,\"overageUnitPrice\":\"0.10\"}");
        JsonNode acc = send("/api/accounts", "{\"externalRef\":\"cp-" + code + "\",\"name\":\"Org\"}").json();
        String invId = send("/api/subscriptions", "{\"accountId\":\"" + acc.get("id").asString()
                + "\",\"planCode\":\"" + code + "\",\"seats\":1,\"startDate\":\"2027-03-01\"}")
                .json().get("initialInvoice").get("id").asString();

        PaymentIntegrationBase.ApiReply reply = send("/api/invoices/" + invId + "/payments",
                "{\"idempotencyKey\":\"pay-closed\"}");
        assertEquals(202, reply.status());
        assertEquals("PENDING", reply.json().get("status").asString());
        assertTrue(reply.json().get("chargeId").isNull());
        assertEquals(3, reply.json().get("attempts").asInt());
    }

    private PaymentIntegrationBase.ApiReply send(String path, String body) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        HttpResponse<String> res = PaymentIntegrationBase.HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        return new PaymentIntegrationBase.ApiReply(res.statusCode(), res.body(),
                PaymentIntegrationBase.JSON.readTree(res.body()));
    }

    private static int findFreeClosedPort() {
        try (ServerSocket s = new ServerSocket(0)) {
            return s.getLocalPort();
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }
}

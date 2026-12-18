package com.example.billing.adapter.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.application.GatewayChargeCommand;
import com.example.billing.application.GatewayChargeOutcome;
import com.example.billing.application.GatewayRefundCommand;
import com.example.billing.application.GatewayRefundOutcome;
import com.example.billing.domain.Money;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class PaymentGatewayHttpClientTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("AC-2, AC-38: sends currency/headers and classifies all charge POST and GET responses")
    @Tag("risk-infra-errors")
    @Tag("risk-storage")
    void classifiesChargeResponsesAndCurrency() throws Exception {
        AtomicInteger status = new AtomicInteger(201);
        AtomicReference<String> body = new AtomicReference<>(
                "{\"chargeId\":\"ch_1\",\"status\":\"SUCCEEDED\",\"declineCode\":null}");
        AtomicReference<String> capturedBody = new AtomicReference<>();
        AtomicReference<String> capturedKey = new AtomicReference<>();
        AtomicReference<String> capturedContentType = new AtomicReference<>();
        AtomicReference<String> capturedQuery = new AtomicReference<>();
        AtomicInteger delayMs = new AtomicInteger(0);

        String baseUrl = startStub(ex -> {
            capturedQuery.set(ex.getRequestURI().getQuery());
            capturedKey.set(ex.getRequestHeaders().getFirst("Idempotency-Key"));
            capturedContentType.set(ex.getRequestHeaders().getFirst("Content-Type"));
            capturedBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            sleepQuietly(delayMs.get());
            respond(ex, status.get(), body.get());
        });

        PaymentGatewayHttpClient client = new PaymentGatewayHttpClient(
                baseUrl, Duration.ofSeconds(1), Duration.ofMillis(250), "EUR", JSON);
        GatewayChargeCommand cmd = new GatewayChargeCommand("pay-1", "inv-9", Money.parse("120.50"));

        GatewayChargeOutcome ok = client.createCharge(cmd);
        assertEquals(GatewayChargeOutcome.Kind.SUCCEEDED, ok.kind());
        assertEquals("ch_1", ok.chargeId());
        assertEquals("pay-1", capturedKey.get());
        assertEquals("application/json", capturedContentType.get());
        JsonNode sent = JSON.readTree(capturedBody.get());
        assertEquals("pay-1", sent.get("merchantReference").asString());
        assertEquals("120.50", sent.get("amount").asString());
        assertEquals("EUR", sent.get("currency").asString());
        assertEquals("Invoice inv-9", sent.get("description").asString());

        body.set("{\"chargeId\":\"ch_2\",\"status\":\"PENDING\",\"declineCode\":null}");
        GatewayChargeOutcome pend = client.createCharge(cmd);
        assertEquals(GatewayChargeOutcome.Kind.PENDING, pend.kind());
        assertEquals("ch_2", pend.chargeId());

        body.set("{\"chargeId\":\"ch_3\",\"status\":\"DECLINED\",\"declineCode\":\"insufficient_funds\"}");
        GatewayChargeOutcome dec = client.createCharge(cmd);
        assertEquals(GatewayChargeOutcome.Kind.DECLINED, dec.kind());
        assertEquals("insufficient_funds", dec.declineCode());

        body.set("{\"chargeId\":\"" + "c".repeat(200) + "\",\"status\":\"DECLINED\",\"declineCode\":\"\"}");
        GatewayChargeOutcome decBlank = client.createCharge(cmd);
        assertEquals(GatewayChargeOutcome.Kind.DECLINED, decBlank.kind());
        assertNull(decBlank.declineCode());

        body.set("{\"chargeId\":\"ch_4\",\"status\":\"DECLINED\",\"declineCode\":\"" + "d".repeat(200) + "\"}");
        assertEquals(GatewayChargeOutcome.Kind.DECLINED, client.createCharge(cmd).kind());

        body.set("{\"chargeId\":\"ch_4\",\"status\":\"DECLINED\"}");
        assertNull(client.createCharge(cmd).declineCode());

        for (int code : new int[] {400, 409, 422}) {
            status.set(code);
            GatewayChargeOutcome rej = client.createCharge(cmd);
            assertEquals(GatewayChargeOutcome.Kind.REJECTED, rej.kind());
            assertEquals(code, rej.httpStatus());
        }
        for (int code : new int[] {429, 500, 502, 503, 504, 200, 202, 301, 401, 403, 404}) {
            status.set(code);
            assertEquals(GatewayChargeOutcome.Kind.TRANSIENT, client.createCharge(cmd).kind());
        }
        status.set(201);
        for (String bad : new String[] {
                "", "not-json", "[]",
                "{\"chargeId\":\"\",\"status\":\"SUCCEEDED\"}",
                "{\"chargeId\":123,\"status\":\"SUCCEEDED\"}",
                "{\"chargeId\":\"" + "c".repeat(201) + "\",\"status\":\"SUCCEEDED\"}",
                "{\"chargeId\":\"ch_1\",\"status\":\"UNKNOWN\"}",
                "{\"chargeId\":\"ch_1\"}",
                "{\"chargeId\":\"ch_1\",\"status\":\"DECLINED\",\"declineCode\":123}",
                "{\"chargeId\":\"ch_1\",\"status\":\"DECLINED\",\"declineCode\":\"" + "d".repeat(201) + "\"}"
        }) {
            body.set(bad);
            assertEquals(GatewayChargeOutcome.Kind.TRANSIENT, client.createCharge(cmd).kind());
        }

        status.set(200);
        body.set("{\"chargeId\":\"ch_7\",\"status\":\"SUCCEEDED\",\"declineCode\":null}");
        GatewayChargeOutcome got = client.fetchChargeStatus("pay-1");
        assertEquals(GatewayChargeOutcome.Kind.SUCCEEDED, got.kind());
        assertEquals("ch_7", got.chargeId());
        assertEquals("merchantReference=pay-1", capturedQuery.get());

        status.set(404);
        assertEquals(GatewayChargeOutcome.Kind.NOT_FOUND, client.fetchChargeStatus("pay-1").kind());
        status.set(503);
        assertEquals(GatewayChargeOutcome.Kind.TRANSIENT, client.fetchChargeStatus("pay-1").kind());

        status.set(201);
        body.set("{\"chargeId\":\"ch_1\",\"status\":\"SUCCEEDED\",\"declineCode\":null}");
        delayMs.set(500);
        assertEquals(GatewayChargeOutcome.Kind.TRANSIENT, client.createCharge(cmd).kind());
        assertEquals(GatewayChargeOutcome.Kind.TRANSIENT, client.fetchChargeStatus("pay-1").kind());
        assertFalse(client.isClosed());
        client.close();
        assertTrue(client.isClosed());
    }

    @Test
    @DisplayName("AC-23, AC-24, AC-38: classifies refund POST/GET responses and closed-port connection errors")
    @Tag("risk-infra-errors")
    @Tag("risk-storage")
    void classifiesRefundResponsesAndClosedPort() throws Exception {
        AtomicInteger status = new AtomicInteger(201);
        AtomicReference<String> body = new AtomicReference<>("{\"refundId\":\"re_1\",\"status\":\"SUCCEEDED\"}");
        AtomicReference<String> capturedBody = new AtomicReference<>();
        AtomicReference<String> capturedKey = new AtomicReference<>();
        AtomicReference<String> capturedQuery = new AtomicReference<>();

        String baseUrl = startStub(ex -> {
            capturedQuery.set(ex.getRequestURI().getQuery());
            capturedKey.set(ex.getRequestHeaders().getFirst("Idempotency-Key"));
            capturedBody.set(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            respond(ex, status.get(), body.get());
        });

        PaymentGatewayHttpClient client = new PaymentGatewayHttpClient(
                baseUrl, Duration.ofSeconds(1), Duration.ofSeconds(1), "USD", JSON);
        GatewayRefundCommand cmd = new GatewayRefundCommand("ref-1", "ch_1", Money.parse("30.00"));

        GatewayRefundOutcome ok = client.createRefund(cmd);
        assertEquals(GatewayRefundOutcome.Kind.SUCCEEDED, ok.kind());
        assertEquals("re_1", ok.refundId());
        assertEquals("ref-1", capturedKey.get());
        JsonNode sent = JSON.readTree(capturedBody.get());
        assertEquals("ch_1", sent.get("chargeId").asString());
        assertEquals("ref-1", sent.get("merchantReference").asString());
        assertEquals("30.00", sent.get("amount").asString());

        body.set("{\"refundId\":\"re_2\",\"status\":\"FAILED\"}");
        GatewayRefundOutcome failed = client.createRefund(cmd);
        assertEquals(GatewayRefundOutcome.Kind.FAILED, failed.kind());
        assertEquals("re_2", failed.refundId());

        for (int code : new int[] {400, 409, 422}) {
            status.set(code);
            GatewayRefundOutcome rej = client.createRefund(cmd);
            assertEquals(GatewayRefundOutcome.Kind.REJECTED, rej.kind());
            assertEquals(code, rej.httpStatus());
        }
        status.set(201);
        for (String bad : new String[] {
                "bad", "[]", "{\"refundId\":\"\",\"status\":\"SUCCEEDED\"}",
                "{\"refundId\":\"" + "r".repeat(201) + "\",\"status\":\"SUCCEEDED\"}",
                "{\"refundId\":\"re_1\",\"status\":\"OTHER\"}",
                "{\"refundId\":\"re_1\"}"
        }) {
            body.set(bad);
            assertEquals(GatewayRefundOutcome.Kind.TRANSIENT, client.createRefund(cmd).kind());
        }

        status.set(200);
        body.set("{\"refundId\":\"re_7\",\"status\":\"SUCCEEDED\"}");
        GatewayRefundOutcome got = client.fetchRefundStatus("ref-1");
        assertEquals(GatewayRefundOutcome.Kind.SUCCEEDED, got.kind());
        assertEquals("re_7", got.refundId());
        assertEquals("merchantReference=ref-1", capturedQuery.get());

        status.set(404);
        assertEquals(GatewayRefundOutcome.Kind.NOT_FOUND, client.fetchRefundStatus("ref-1").kind());
        status.set(503);
        assertEquals(GatewayRefundOutcome.Kind.TRANSIENT, client.fetchRefundStatus("ref-1").kind());

        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        PaymentGatewayHttpClient closedClient = new PaymentGatewayHttpClient(
                "http://127.0.0.1:" + closedPort, Duration.ofMillis(300), Duration.ofMillis(300), "USD", JSON);
        assertEquals(GatewayChargeOutcome.Kind.TRANSIENT,
                closedClient.createCharge(new GatewayChargeCommand("p", "i", Money.parse("1.00"))).kind());
        assertEquals(GatewayRefundOutcome.Kind.TRANSIENT, closedClient.fetchRefundStatus("r").kind());
        client.close();
        closedClient.close();
    }

    private String startStub(com.sun.net.httpserver.HttpHandler handler) throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", handler);
        server.start();
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static void respond(HttpExchange ex, int status, String payload) throws IOException {
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(status, bytes.length);
        ex.getResponseBody().write(bytes);
        ex.close();
    }

    private static void sleepQuietly(int millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }
}

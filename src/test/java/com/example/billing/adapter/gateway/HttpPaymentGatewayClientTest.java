package com.example.billing.adapter.gateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.application.GatewayChargeCommand;
import com.example.billing.application.GatewayChargeOutcome;
import com.example.billing.application.GatewayRefundCommand;
import com.example.billing.application.GatewayRefundOutcome;
import com.example.billing.application.GatewayRefundStatusOutcome;
import com.example.billing.application.GatewayStatusOutcome;
import com.example.billing.domain.Money;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class HttpPaymentGatewayClientTest {

    private HttpServer server;
    private String baseUrl;
    private volatile int nextStatus = 201;
    private volatile String nextBody = "{\"chargeId\":\"ch_1\",\"status\":\"SUCCEEDED\",\"declineCode\":null}";
    private volatile long nextDelayMs;
    private final AtomicReference<String> lastBody = new AtomicReference<>();
    private final AtomicReference<String> lastIdemKey = new AtomicReference<>();
    private final AtomicInteger calls = new AtomicInteger();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/", exchange -> {
            calls.incrementAndGet();
            lastIdemKey.set(exchange.getRequestHeaders().getFirst("Idempotency-Key"));
            lastBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            if (nextDelayMs > 0L) {
                sleepQuietly(nextDelayMs);
            }
            byte[] bytes = nextBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(nextStatus, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    private static void sleepQuietly(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    @DisplayName("AC-2, AC-38: передача валюты и полная классификация ответов списания и статуса")
    @Tag("risk-infra-errors")
    @Tag("risk-storage")
    void sendsConfiguredCurrencyAndClassifiesAllChargeAndStatusResponses() throws IOException {
        HttpPaymentGatewayClient client = HttpPaymentGatewayClient.create(
                baseUrl, Duration.ofMillis(300), Duration.ofMillis(250), "EUR");
        GatewayChargeCommand cmd = new GatewayChargeCommand("pay-1", "inv-1", Money.parse("120.50"));

        assertEquals(GatewayChargeOutcome.succeeded("ch_1"), client.charge(cmd));
        assertEquals("pay-1", lastIdemKey.get());
        assertTrue(lastBody.get().contains("\"currency\":\"EUR\""));
        assertTrue(lastBody.get().contains("\"description\":\"Invoice inv-1\""));

        nextBody = "{\"chargeId\":\"ch_2\",\"status\":\"PENDING\",\"declineCode\":null}";
        assertEquals(GatewayChargeOutcome.pending("ch_2"), client.charge(cmd));
        nextBody = "{\"chargeId\":\"ch_3\",\"status\":\"DECLINED\",\"declineCode\":null}";
        assertEquals(GatewayChargeOutcome.declined("ch_3", null), client.charge(cmd));
        String exact200 = "c".repeat(200);
        nextBody = "{\"chargeId\":\"" + exact200 + "\",\"status\":\"DECLINED\",\"declineCode\":\"" + exact200 + "\"}";
        assertEquals(GatewayChargeOutcome.declined(exact200, exact200), client.charge(cmd));
        nextBody = "{\"chargeId\":\"ch_3\",\"status\":\"DECLINED\",\"declineCode\":\"no_funds\"}";
        assertEquals(GatewayChargeOutcome.declined("ch_3", "no_funds"), client.charge(cmd));

        for (int rej : List.of(400, 409, 422)) {
            nextStatus = rej;
            assertEquals(GatewayChargeOutcome.rejected(rej), client.charge(cmd));
        }
        for (int tr : List.of(429, 500, 502, 503, 504, 200, 202, 301, 401, 403, 404)) {
            nextStatus = tr;
            assertTrue(client.charge(cmd).isTransient(), "status " + tr);
        }

        nextStatus = 201;
        String over200 = "c".repeat(201);
        for (String badBody : List.of("not-json", "[]", "{\"chargeId\":\"ch_1\",\"status\":\"WEIRD\"}",
                "{\"chargeId\":\"\",\"status\":\"SUCCEEDED\"}",
                "{\"chargeId\":\"" + over200 + "\",\"status\":\"SUCCEEDED\"}",
                "{\"chargeId\":\"ch_1\",\"status\":\"DECLINED\",\"declineCode\":\"" + over200 + "\"}")) {
            nextBody = badBody;
            assertTrue(client.charge(cmd).isTransient(), "body " + badBody);
        }

        nextBody = "{\"chargeId\":\"ch_1\",\"status\":\"SUCCEEDED\",\"declineCode\":null}";
        nextDelayMs = 600L;
        assertTrue(client.charge(cmd).isTransient());
        nextDelayMs = 0L;

        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        HttpPaymentGatewayClient deadClient = HttpPaymentGatewayClient.create(
                "http://127.0.0.1:" + closedPort, Duration.ofMillis(200), Duration.ofMillis(200), "USD");
        assertTrue(deadClient.charge(cmd).isTransient());
        assertEquals(GatewayStatusOutcome.Kind.TRANSIENT_ERROR, deadClient.getChargeStatus("pay-1").kind());
        assertTrue(deadClient.refund(new GatewayRefundCommand("ref-1", "ch_1", Money.parse("10.00"))).isTransient());
        assertEquals(GatewayRefundStatusOutcome.Kind.TRANSIENT_ERROR, deadClient.getRefundStatus("ref-1").kind());
    }

    @Test
    @DisplayName("AC-38: классификация ответов возврата и запросов статуса списания и возврата")
    @Tag("risk-infra-errors")
    void classifiesRefundAndStatusQueries() {
        HttpPaymentGatewayClient client = HttpPaymentGatewayClient.create(
                baseUrl, Duration.ofMillis(300), Duration.ofMillis(300), "USD");
        GatewayRefundCommand rcmd = new GatewayRefundCommand("ref-1", "ch_1", Money.parse("30.00"));

        nextStatus = 201;
        nextBody = "{\"refundId\":\"re_1\",\"status\":\"SUCCEEDED\"}";
        assertEquals(GatewayRefundOutcome.succeeded("re_1"), client.refund(rcmd));
        nextBody = "{\"refundId\":\"re_2\",\"status\":\"FAILED\"}";
        assertEquals(GatewayRefundOutcome.failed("re_2"), client.refund(rcmd));
        nextBody = "{\"refundId\":\"\",\"status\":\"SUCCEEDED\"}";
        assertTrue(client.refund(rcmd).isTransient());
        nextStatus = 422;
        assertEquals(GatewayRefundOutcome.rejected(422), client.refund(rcmd));

        nextStatus = 200;
        nextBody = "{\"chargeId\":\"ch_7\",\"status\":\"SUCCEEDED\",\"declineCode\":null}";
        assertEquals(GatewayStatusOutcome.succeeded("ch_7"), client.getChargeStatus("pay-1"));
        nextBody = "{\"chargeId\":\"ch_8\",\"status\":\"PENDING\",\"declineCode\":null}";
        assertEquals(GatewayStatusOutcome.pending("ch_8"), client.getChargeStatus("pay-1"));
        nextBody = "{\"chargeId\":\"ch_9\",\"status\":\"DECLINED\",\"declineCode\":\"bad\"}";
        assertEquals(GatewayStatusOutcome.declined("ch_9", "bad"), client.getChargeStatus("pay-1"));
        nextStatus = 404;
        assertEquals(GatewayStatusOutcome.notFound(), client.getChargeStatus("pay-1"));
        nextStatus = 503;
        assertEquals(GatewayStatusOutcome.Kind.TRANSIENT_ERROR, client.getChargeStatus("pay-1").kind());

        nextStatus = 200;
        nextBody = "{\"refundId\":\"re_7\",\"status\":\"FAILED\"}";
        assertEquals(GatewayRefundStatusOutcome.Kind.FAILED, client.getRefundStatus("ref-1").kind());
        assertEquals("re_7", client.getRefundStatus("ref-1").refundId());
        nextStatus = 404;
        assertEquals(GatewayRefundStatusOutcome.notFound(), client.getRefundStatus("ref-1"));
        nextStatus = 500;
        assertEquals(GatewayRefundStatusOutcome.transientError(), client.getRefundStatus("ref-1"));
    }
}

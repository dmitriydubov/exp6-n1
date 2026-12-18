package com.example.billing.adapter.web;

import com.example.billing.application.GatewayChargeCommand;
import com.example.billing.application.GatewayChargeOutcome;
import com.example.billing.application.GatewayRefundCommand;
import com.example.billing.application.GatewayRefundOutcome;
import com.example.billing.application.GatewayRefundStatusOutcome;
import com.example.billing.application.GatewayStatusOutcome;
import com.example.billing.application.PaymentGatewayPort;
import com.example.billing.application.WebhookSignatureVerifier;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

abstract class PaymentIntegrationBase {

    static final Instant T0 = Instant.parse("2027-03-10T12:00:00Z");
    static final String DEFAULT_SECRET = "local-dev-secret";
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final JsonMapper JSON = JsonMapper.builder().build();

    static final HttpServer GATEWAY_SERVER = startGatewayStub();
    static final List<RecordedGatewayCall> GATEWAY_CALLS = new CopyOnWriteArrayList<>();
    static volatile StubResponder gatewayResponder = PaymentIntegrationBase::defaultStubResponse;

    @Value("${local.server.port}")
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MutableClock testClock;

    @Autowired
    TxSpyState txSpyState;

    record RecordedGatewayCall(String method, String pathAndQuery, String contentType, String idemKey, String body) {
    }

    record StubReply(int status, String body, long delayMs) {
        StubReply(int status, String body) {
            this(status, body, 0L);
        }
    }

    @FunctionalInterface
    interface StubResponder {
        StubReply respond(RecordedGatewayCall call) throws InterruptedException;
    }

    record ApiReply(int status, String rawBody, JsonNode json) {
    }

    record SeededInvoice(String accountId, String subscriptionId, String invoiceId) {
    }

    @DynamicPropertySource
    static void registerGatewayProperties(DynamicPropertyRegistry registry) {
        registry.add("billing.gateway.base-url", () -> "http://127.0.0.1:" + GATEWAY_SERVER.getAddress().getPort());
        registry.add("billing.gateway.initial-backoff", () -> "PT0.03S");
    }

    @BeforeEach
    void resetIntegrationState() {
        testClock.setInstant(T0);
        txSpyState.reset();
        GATEWAY_CALLS.clear();
        gatewayResponder = PaymentIntegrationBase::defaultStubResponse;
        jdbc.sql("DELETE FROM refunds").update();
        jdbc.sql("DELETE FROM payments").update();
        jdbc.sql("DELETE FROM outbox_events").update();
        jdbc.sql("DELETE FROM payment_gateway_events").update();
        jdbc.sql("DELETE FROM invoice_lines").update();
        jdbc.sql("DELETE FROM invoices").update();
        jdbc.sql("DELETE FROM usage_records").update();
        jdbc.sql("DELETE FROM subscriptions").update();
        jdbc.sql("DELETE FROM accounts").update();
        jdbc.sql("DELETE FROM plans").update();
        jdbc.sql("DELETE FROM audit_events").update();
    }

    private static HttpServer startGatewayStub() {
        try {
            HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            srv.setExecutor(Executors.newCachedThreadPool());
            srv.createContext("/", PaymentIntegrationBase::handleStubExchange);
            srv.start();
            return srv;
        } catch (IOException ex) {
            throw new IllegalStateException("Failed to start gateway stub", ex);
        }
    }

    private static void handleStubExchange(HttpExchange ex) throws IOException {
        URI uri = ex.getRequestURI();
        String path = uri.getRawQuery() == null ? uri.getPath() : uri.getPath() + "?" + uri.getRawQuery();
        String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        RecordedGatewayCall call = new RecordedGatewayCall(
                ex.getRequestMethod(), path,
                ex.getRequestHeaders().getFirst("Content-Type"),
                ex.getRequestHeaders().getFirst("Idempotency-Key"), body);
        GATEWAY_CALLS.add(call);
        StubReply reply;
        try {
            reply = gatewayResponder.respond(call);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            reply = new StubReply(503, "{}");
        }
        if (reply.delayMs() > 0L) {
            sleepQuietly(reply.delayMs());
        }
        byte[] bytes = reply.body().getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().add("Content-Type", "application/json");
        ex.sendResponseHeaders(reply.status(), bytes.length);
        try (OutputStream os = ex.getResponseBody()) {
            os.write(bytes);
        }
    }

    static StubReply defaultStubResponse(RecordedGatewayCall call) {
        if ("POST".equals(call.method()) && "/v1/charges".equals(call.pathAndQuery())) {
            return new StubReply(201, "{\"chargeId\":\"ch_1\",\"status\":\"SUCCEEDED\",\"declineCode\":null}");
        }
        if ("POST".equals(call.method()) && "/v1/refunds".equals(call.pathAndQuery())) {
            return new StubReply(201, "{\"refundId\":\"re_1\",\"status\":\"SUCCEEDED\"}");
        }
        if ("GET".equals(call.method()) && call.pathAndQuery().startsWith("/v1/charges")) {
            return new StubReply(200, "{\"chargeId\":\"ch_1\",\"status\":\"SUCCEEDED\",\"declineCode\":null}");
        }
        return new StubReply(200, "{\"refundId\":\"re_1\",\"status\":\"SUCCEEDED\"}");
    }

    private static void sleepQuietly(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    SeededInvoice seedStandardInvoice() throws Exception {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        ApiReply plan = getJson("/api/plans/PAY_M");
        if (plan.status() == 404) {
            postJson("/api/plans", "{\"code\":\"PAY_M\",\"name\":\"Pay Monthly\",\"tier\":\"GROWTH\","
                    + "\"cycle\":\"MONTHLY\",\"basePrice\":\"60.25\",\"includedUnits\":100,"
                    + "\"overageUnitPrice\":\"0.10\"}");
        }
        ApiReply acc = postJson("/api/accounts",
                "{\"externalRef\":\"org-" + suffix + "\",\"name\":\"Org A\"}");
        String accountId = acc.json().get("id").asString();
        ApiReply sub = postJson("/api/subscriptions",
                "{\"accountId\":\"" + accountId + "\",\"planCode\":\"PAY_M\",\"seats\":2,\"startDate\":\"2027-03-01\"}");
        return new SeededInvoice(
                accountId,
                sub.json().get("subscription").get("id").asString(),
                sub.json().get("initialInvoice").get("id").asString());
    }

    ApiReply getJson(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).GET().build();
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        return new ApiReply(resp.statusCode(), resp.body(), parseTreeOrNull(resp.body()));
    }

    ApiReply postJson(String path, String jsonBody) throws Exception {
        return postRaw(path, Map.of("Content-Type", "application/json"), jsonBody.getBytes(StandardCharsets.UTF_8));
    }

    ApiReply postRaw(String path, Map<String, String> headers, byte[] rawBody) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .POST(HttpRequest.BodyPublishers.ofByteArray(rawBody));
        for (Map.Entry<String, String> h : headers.entrySet()) {
            builder.header(h.getKey(), h.getValue());
        }
        HttpResponse<String> resp = HTTP.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        return new ApiReply(resp.statusCode(), resp.body(), parseTreeOrNull(resp.body()));
    }

    ApiReply postSignedWebhook(String secret, String timestamp, byte[] rawBody) throws Exception {
        WebhookSignatureVerifier signer = new WebhookSignatureVerifier(
                secret, Duration.ofMinutes(5), Clock.fixed(T0, ZoneOffset.UTC));
        String header = "t=" + timestamp + ",v1=" + signer.computeHex(timestamp, rawBody);
        return postRaw("/api/payment-gateway/webhooks", Map.of("Gateway-Signature", header), rawBody);
    }

    private static JsonNode parseTreeOrNull(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return JSON.readTree(body);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    static final class MutableClock extends Clock {
        private volatile Instant current = T0;

        void setInstant(Instant next) {
            this.current = next;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return current;
        }
    }

    static final class TxSpyState {
        final AtomicBoolean sawActiveTransaction = new AtomicBoolean(false);
        final AtomicBoolean sawGatewayInvocation = new AtomicBoolean(false);

        void record() {
            sawGatewayInvocation.set(true);
            if (TransactionSynchronizationManager.isActualTransactionActive()) {
                sawActiveTransaction.set(true);
            }
        }

        void reset() {
            sawActiveTransaction.set(false);
            sawGatewayInvocation.set(false);
        }
    }

    @TestConfiguration
    static class IntegrationTestConfig {

        @Bean
        @Primary
        MutableClock testMutableClock() {
            return new MutableClock();
        }

        @Bean
        TxSpyState txSpyState() {
            return new TxSpyState();
        }

        @Bean
        BeanPostProcessor gatewayTxSpyPostProcessor(TxSpyState spyState) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                    if (bean instanceof PaymentGatewayPort delegate) {
                        return wrapGateway(delegate, spyState);
                    }
                    return bean;
                }
            };
        }

        private static PaymentGatewayPort wrapGateway(PaymentGatewayPort delegate, TxSpyState spy) {
            return new PaymentGatewayPort() {
                @Override
                public GatewayChargeOutcome charge(GatewayChargeCommand command) {
                    spy.record();
                    return delegate.charge(command);
                }

                @Override
                public GatewayStatusOutcome getChargeStatus(String merchantReference) {
                    spy.record();
                    return delegate.getChargeStatus(merchantReference);
                }

                @Override
                public GatewayRefundOutcome refund(GatewayRefundCommand command) {
                    spy.record();
                    return delegate.refund(command);
                }

                @Override
                public GatewayRefundStatusOutcome getRefundStatus(String merchantReference) {
                    spy.record();
                    return delegate.getRefundStatus(merchantReference);
                }
            };
        }
    }
}

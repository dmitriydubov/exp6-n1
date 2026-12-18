package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertFalse;

import com.example.billing.adapter.web.PaymentIntegrationTestSupport.GatewayStubServer;
import com.example.billing.adapter.web.PaymentIntegrationTestSupport.MutableClock;
import com.example.billing.application.GatewayChargeCommand;
import com.example.billing.application.GatewayChargeOutcome;
import com.example.billing.application.GatewayRefundCommand;
import com.example.billing.application.GatewayRefundOutcome;
import com.example.billing.application.PaymentGatewayClient;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "billing.gateway.initial-backoff=PT0.01S",
                "billing.payments.reconcile-interval=PT1H",
                "billing.outbox.publish-interval=PT1S"
        }
)
@Import(PaymentIntegrationBase.TestInfraConfig.class)
abstract class PaymentIntegrationBase {

    static final GatewayStubServer STUB = new GatewayStubServer();
    static final HttpClient HTTP = HttpClient.newHttpClient();
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final AtomicInteger VERIFIED_NON_TX_CALLS = new AtomicInteger();

    @Value("${local.server.port}")
    int port;

    @Autowired
    JdbcClient jdbc;

    @Autowired
    MutableClock clock;

    @DynamicPropertySource
    static void gatewayProperties(DynamicPropertyRegistry registry) {
        registry.add("billing.gateway.base-url", STUB::baseUrl);
    }

    @BeforeEach
    void resetState() {
        clock.reset();
        STUB.reset();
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

    record HttpReply(int status, String rawBody, JsonNode json) {
    }

    record InvoiceFixture(String accountId, String subscriptionId, String invoiceId) {
    }

    InvoiceFixture createOpenInvoice() throws Exception {
        String sfx = UUID.randomUUID().toString().substring(0, 8).toUpperCase();
        String planCode = "PAY_M_" + sfx;
        post("/api/plans", "{\"code\":\"" + planCode + "\",\"name\":\"Pay Monthly\",\"tier\":\"GROWTH\","
                + "\"cycle\":\"MONTHLY\",\"basePrice\":\"60.25\",\"includedUnits\":100,\"overageUnitPrice\":\"0.10\"}");
        HttpReply acc = post("/api/accounts", "{\"externalRef\":\"org-" + sfx + "\",\"name\":\"Org " + sfx + "\"}");
        String accId = acc.json().get("id").asString();
        HttpReply sub = post("/api/subscriptions", "{\"accountId\":\"" + accId + "\",\"planCode\":\""
                + planCode + "\",\"seats\":2,\"startDate\":\"2027-03-01\"}");
        return new InvoiceFixture(accId, sub.json().get("subscription").get("id").asString(),
                sub.json().get("initialInvoice").get("id").asString());
    }

    HttpReply get(String path) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET().build();
        return send(req);
    }

    HttpReply post(String path, String jsonBody) throws Exception {
        HttpRequest req = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(jsonBody))
                .build();
        return send(req);
    }

    HttpReply postWebhook(String signatureHeader, byte[] rawBody, String contentType) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + "/api/payment-gateway/webhooks"));
        if (signatureHeader != null) {
            b.header("Gateway-Signature", signatureHeader);
        }
        if (contentType != null) {
            b.header("Content-Type", contentType);
        }
        b.POST(HttpRequest.BodyPublishers.ofByteArray(rawBody));
        return send(b.build());
    }

    String sign(String secret, long epochSecond, byte[] body) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        mac.update(Long.toString(epochSecond).getBytes(StandardCharsets.UTF_8));
        mac.update((byte) '.');
        return "t=" + epochSecond + ",v1=" + HexFormat.of().formatHex(mac.doFinal(body));
    }

    String signDefault(byte[] body) throws Exception {
        return sign(PaymentIntegrationTestSupport.DEFAULT_SECRET, clock.instant().getEpochSecond(), body);
    }

    private static HttpReply send(HttpRequest req) throws Exception {
        HttpResponse<String> resp = HTTP.send(req, HttpResponse.BodyHandlers.ofString());
        JsonNode parsed = resp.body().isBlank() ? null : tryReadTree(resp.body());
        return new HttpReply(resp.statusCode(), resp.body(), parsed);
    }

    private static JsonNode tryReadTree(String body) {
        try {
            return JSON.readTree(body);
        } catch (Exception ex) {
            return null;
        }
    }

    @TestConfiguration
    static class TestInfraConfig {

        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock();
        }

        @Bean
        static BeanPostProcessor nonTxGatewayAsserter() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
                    if (bean instanceof PaymentGatewayClient delegate) {
                        return new NonTransactionalAssertingGatewayClient(delegate);
                    }
                    return bean;
                }
            };
        }
    }

    static final class NonTransactionalAssertingGatewayClient implements PaymentGatewayClient {
        private final PaymentGatewayClient delegate;

        NonTransactionalAssertingGatewayClient(PaymentGatewayClient delegate) {
            this.delegate = delegate;
        }

        @Override
        public GatewayChargeOutcome createCharge(GatewayChargeCommand command) {
            assertNoActiveTx();
            return delegate.createCharge(command);
        }

        @Override
        public GatewayChargeOutcome fetchChargeStatus(String paymentId) {
            assertNoActiveTx();
            return delegate.fetchChargeStatus(paymentId);
        }

        @Override
        public GatewayRefundOutcome createRefund(GatewayRefundCommand command) {
            assertNoActiveTx();
            return delegate.createRefund(command);
        }

        @Override
        public GatewayRefundOutcome fetchRefundStatus(String refundId) {
            assertNoActiveTx();
            return delegate.fetchRefundStatus(refundId);
        }

        private static void assertNoActiveTx() {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive(),
                    "Gateway call must execute outside database transaction");
            VERIFIED_NON_TX_CALLS.incrementAndGet();
        }
    }
}

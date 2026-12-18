package com.example.billing.adapter.gateway;

import com.example.billing.application.GatewayChargeCommand;
import com.example.billing.application.GatewayChargeOutcome;
import com.example.billing.application.GatewayRefundCommand;
import com.example.billing.application.GatewayRefundOutcome;
import com.example.billing.application.GatewayRefundStatusOutcome;
import com.example.billing.application.GatewayStatusOutcome;
import com.example.billing.application.PaymentGatewayPort;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * RestClient adapter for external payment gateway charge, refund, and status endpoints.
 */
public class HttpPaymentGatewayClient implements PaymentGatewayPort {

    private static final String HEADER_IDEMPOTENCY = "Idempotency-Key";

    private final RestClient restClient;
    private final String currency;
    private final Handler<GatewayChargeOutcome> chargePost;
    private final Handler<GatewayStatusOutcome> chargeGet;
    private final Handler<GatewayRefundOutcome> refundPost;
    private final Handler<GatewayRefundStatusOutcome> refundGet;

    private record Handler<T>(BiFunction<Integer, byte[], T> mapper, Supplier<T> fallback) {
    }

    public HttpPaymentGatewayClient(RestClient restClient, JsonMapper jsonMapper, String currency) {
        GatewayResponseClassifier cls = new GatewayResponseClassifier(jsonMapper);
        this.restClient = restClient;
        this.currency = currency;
        this.chargePost = new Handler<>(cls::classifyChargePost, GatewayChargeOutcome::transientError);
        this.chargeGet = new Handler<>(cls::classifyChargeGet, GatewayStatusOutcome::transientError);
        this.refundPost = new Handler<>(cls::classifyRefundPost, GatewayRefundOutcome::transientError);
        this.refundGet = new Handler<>(cls::classifyRefundGet, GatewayRefundStatusOutcome::transientError);
    }

    public static HttpPaymentGatewayClient create(
            String baseUrl, Duration connectTimeout, Duration readTimeout, String currency) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(connectTimeout).build());
        factory.setReadTimeout(readTimeout);
        RestClient client = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
        return new HttpPaymentGatewayClient(client, JsonMapper.builder().build(), currency);
    }

    @Override
    public GatewayChargeOutcome charge(GatewayChargeCommand cmd) {
        return post("/v1/charges", cmd.paymentId(), Map.of("merchantReference", cmd.paymentId(),
                "amount", cmd.amount().toString(), "currency", currency,
                "description", "Invoice " + cmd.invoiceId()), chargePost);
    }

    @Override
    public GatewayStatusOutcome getChargeStatus(String merchantReference) {
        return get("/v1/charges?merchantReference={ref}", merchantReference, chargeGet);
    }

    @Override
    public GatewayRefundOutcome refund(GatewayRefundCommand cmd) {
        return post("/v1/refunds", cmd.refundId(), Map.of("chargeId", cmd.chargeId(),
                "merchantReference", cmd.refundId(), "amount", cmd.amount().toString()), refundPost);
    }

    @Override
    public GatewayRefundStatusOutcome getRefundStatus(String merchantReference) {
        return get("/v1/refunds?merchantReference={ref}", merchantReference, refundGet);
    }

    private <T> T post(String uri, String idempotencyKey, Map<String, String> payload, Handler<T> handler) {
        try {
            return restClient.post().uri(uri).contentType(MediaType.APPLICATION_JSON)
                    .header(HEADER_IDEMPOTENCY, idempotencyKey).body(payload)
                    .exchange((req, res) -> handler.mapper().apply(
                            res.getStatusCode().value(), res.getBody().readAllBytes()));
        } catch (ResourceAccessException ex) {
            return handler.fallback().get();
        }
    }

    private <T> T get(String uriTemplate, String merchantReference, Handler<T> handler) {
        try {
            return restClient.get().uri(uriTemplate, merchantReference)
                    .exchange((req, res) -> handler.mapper().apply(
                            res.getStatusCode().value(), res.getBody().readAllBytes()));
        } catch (ResourceAccessException ex) {
            return handler.fallback().get();
        }
    }
}

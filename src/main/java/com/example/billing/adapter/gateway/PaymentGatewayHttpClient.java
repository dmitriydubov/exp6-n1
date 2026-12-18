package com.example.billing.adapter.gateway;

import com.example.billing.application.GatewayChargeCommand;
import com.example.billing.application.GatewayChargeOutcome;
import com.example.billing.application.GatewayRefundCommand;
import com.example.billing.application.GatewayRefundOutcome;
import com.example.billing.application.PaymentGatewayClient;
import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.function.Function;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

/**
 * HTTP client adapter for the external payment gateway built on RestClient with explicit timeouts.
 */
public class PaymentGatewayHttpClient implements PaymentGatewayClient, AutoCloseable {

    private static final int HTTP_OK = 200;
    private static final int HTTP_CREATED = 201;
    private static final int HTTP_BAD_REQUEST = 400;
    private static final int HTTP_NOT_FOUND = 404;
    private static final int HTTP_CONFLICT = 409;
    private static final int HTTP_UNPROCESSABLE = 422;

    private final HttpClient httpClient;
    private final RestClient restClient;
    private final String currency;
    private final OutcomeCodec<GatewayChargeOutcome> chargeCodec;
    private final OutcomeCodec<GatewayRefundOutcome> refundCodec;

    public PaymentGatewayHttpClient(
            String baseUrl,
            Duration connectTimeout,
            Duration readTimeout,
            String currency,
            JsonMapper jsonMapper
    ) {
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(connectTimeout)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(this.httpClient);
        requestFactory.setReadTimeout(readTimeout);
        this.restClient = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory).build();
        this.currency = currency;
        GatewayPayloadParser parser = new GatewayPayloadParser(jsonMapper);
        this.chargeCodec = new OutcomeCodec<>(parser::parseCharge, GatewayChargeOutcome::rejected,
                GatewayChargeOutcome::notFound, GatewayChargeOutcome::transientFailure);
        this.refundCodec = new OutcomeCodec<>(parser::parseRefund, GatewayRefundOutcome::rejected,
                GatewayRefundOutcome::notFound, GatewayRefundOutcome::transientFailure);
    }

    @Override
    public GatewayChargeOutcome createCharge(GatewayChargeCommand command) {
        ChargePayload body = new ChargePayload(
                command.paymentId(), command.amount().toString(), currency, "Invoice " + command.invoiceId());
        return postJson("/v1/charges", command.paymentId(), body, chargeCodec);
    }

    @Override
    public GatewayChargeOutcome fetchChargeStatus(String paymentId) {
        return getByReference("/v1/charges?merchantReference={ref}", paymentId, chargeCodec);
    }

    @Override
    public GatewayRefundOutcome createRefund(GatewayRefundCommand command) {
        RefundPayload body = new RefundPayload(
                command.chargeId(), command.refundId(), command.amount().toString());
        return postJson("/v1/refunds", command.refundId(), body, refundCodec);
    }

    @Override
    public GatewayRefundOutcome fetchRefundStatus(String refundId) {
        return getByReference("/v1/refunds?merchantReference={ref}", refundId, refundCodec);
    }

    @Override
    public void close() {
        httpClient.close();
    }

    boolean isClosed() {
        return httpClient.isTerminated();
    }

    private <T> T postJson(String path, String idempotencyKey, Object body, OutcomeCodec<T> codec) {
        try {
            return restClient.post()
                    .uri(path)
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("Idempotency-Key", idempotencyKey)
                    .body(body)
                    .exchange((req, resp) -> classifyPost(resp.getStatusCode().value(), readBody(resp), codec));
        } catch (ResourceAccessException ex) {
            return codec.transientFailure().get();
        }
    }

    private <T> T getByReference(String pathTemplate, String reference, OutcomeCodec<T> codec) {
        try {
            return restClient.get()
                    .uri(pathTemplate, reference)
                    .exchange((req, resp) -> classifyGet(resp.getStatusCode().value(), readBody(resp), codec));
        } catch (ResourceAccessException ex) {
            return codec.transientFailure().get();
        }
    }

    private static byte[] readBody(RestClient.RequestHeadersSpec.ConvertibleClientHttpResponse resp)
            throws IOException {
        return resp.getBody().readAllBytes();
    }

    private static <T> T classifyPost(int status, byte[] body, OutcomeCodec<T> codec) {
        return switch (status) {
            case HTTP_CREATED -> codec.parseBody().apply(body);
            case HTTP_BAD_REQUEST, HTTP_CONFLICT, HTTP_UNPROCESSABLE -> codec.rejected().apply(status);
            default -> codec.transientFailure().get();
        };
    }

    private static <T> T classifyGet(int status, byte[] body, OutcomeCodec<T> codec) {
        return switch (status) {
            case HTTP_OK -> codec.parseBody().apply(body);
            case HTTP_NOT_FOUND -> codec.notFound().get();
            default -> codec.transientFailure().get();
        };
    }

    private record ChargePayload(String merchantReference, String amount, String currency, String description) {
    }

    private record RefundPayload(String chargeId, String merchantReference, String amount) {
    }

    private record OutcomeCodec<T>(
            Function<byte[], T> parseBody,
            IntFunction<T> rejected,
            Supplier<T> notFound,
            Supplier<T> transientFailure
    ) {
    }
}

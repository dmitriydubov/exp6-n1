package com.example.billing.config;

import com.example.billing.adapter.gateway.PaymentGatewayHttpClient;
import com.example.billing.adapter.gateway.ThreadBackoffSleeper;
import com.example.billing.adapter.outbox.JacksonOutboxPayloadSerializer;
import com.example.billing.adapter.outbox.LoggingOutboxPublisher;
import com.example.billing.adapter.web.JacksonWebhookPayloadParser;
import com.example.billing.application.BackoffSleeper;
import com.example.billing.application.GatewayOperationRunner;
import com.example.billing.application.GatewayRetryExecutor;
import com.example.billing.application.OutboxEventPublisher;
import com.example.billing.application.OutboxPayloadSerializer;
import com.example.billing.application.PaymentGatewayClient;
import com.example.billing.application.WebhookPayloadParser;
import com.example.billing.application.WebhookSignatureVerifier;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires external gateway client, backoff, webhook verification/parsing, and outbox adapters.
 */
@Configuration
@EnableConfigurationProperties({GatewayProperties.class, PaymentProperties.class, OutboxProperties.class})
public class PaymentAdapterConfiguration {

    private final GatewayProperties gatewayProps;
    private final JsonMapper jsonMapper;

    public PaymentAdapterConfiguration(GatewayProperties gatewayProps, JsonMapper jsonMapper) {
        this.gatewayProps = gatewayProps;
        this.jsonMapper = jsonMapper;
    }

    @Bean
    public PaymentGatewayClient paymentGatewayClient() {
        return new PaymentGatewayHttpClient(
                gatewayProps.baseUrl(),
                gatewayProps.connectTimeout(),
                gatewayProps.readTimeout(),
                gatewayProps.currency(),
                jsonMapper);
    }

    @Bean
    public BackoffSleeper backoffSleeper() {
        return new ThreadBackoffSleeper();
    }

    @Bean
    public GatewayRetryExecutor gatewayRetryExecutor(BackoffSleeper sleeper) {
        return new GatewayRetryExecutor(gatewayProps.maxAttempts(), gatewayProps.initialBackoff(), sleeper);
    }

    @Bean
    public GatewayOperationRunner gatewayOperationRunner(
            PaymentGatewayClient gateway,
            GatewayRetryExecutor retries
    ) {
        return new GatewayOperationRunner(gateway, retries);
    }

    @Bean
    public OutboxPayloadSerializer outboxPayloadSerializer() {
        return new JacksonOutboxPayloadSerializer(jsonMapper);
    }

    @Bean
    public OutboxEventPublisher outboxEventPublisher() {
        return new LoggingOutboxPublisher();
    }

    @Bean
    public WebhookPayloadParser webhookPayloadParser() {
        return new JacksonWebhookPayloadParser(jsonMapper);
    }

    @Bean
    public WebhookSignatureVerifier webhookSignatureVerifier(Clock clock) {
        return new WebhookSignatureVerifier(
                gatewayProps.webhookSecret(), gatewayProps.signatureTolerance(), clock);
    }
}

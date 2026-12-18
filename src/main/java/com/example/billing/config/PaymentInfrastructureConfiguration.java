package com.example.billing.config;

import com.example.billing.adapter.gateway.HttpPaymentGatewayClient;
import com.example.billing.adapter.outbox.LoggingOutboxPublisher;
import com.example.billing.adapter.outbox.ThreadBackoffSleeper;
import com.example.billing.adapter.web.WebhookPayloadParser;
import com.example.billing.application.BackoffSleeper;
import com.example.billing.application.GatewayRetryPolicy;
import com.example.billing.application.GatewayRetryRunner;
import com.example.billing.application.OutboxPublisherPort;
import com.example.billing.application.PaymentGatewayPort;
import com.example.billing.application.WebhookSignatureVerifier;
import java.time.Clock;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * Wires external gateway HTTP adapter, retry policy, outbox publisher, and webhook parsers.
 */
@Configuration
@EnableConfigurationProperties({GatewayProperties.class, PaymentProperties.class, OutboxProperties.class})
public class PaymentInfrastructureConfiguration {

    @Bean
    @ConditionalOnMissingBean(PaymentGatewayPort.class)
    public PaymentGatewayPort paymentGatewayPort(GatewayProperties props) {
        return HttpPaymentGatewayClient.create(
                props.baseUrl(), props.connectTimeout(), props.readTimeout(), props.currency());
    }

    @Bean
    @ConditionalOnMissingBean(BackoffSleeper.class)
    public BackoffSleeper backoffSleeper() {
        return new ThreadBackoffSleeper();
    }

    @Bean
    public GatewayRetryRunner gatewayRetryRunner(GatewayProperties props, BackoffSleeper sleeper) {
        return new GatewayRetryRunner(new GatewayRetryPolicy(props.maxAttempts(), props.initialBackoff()), sleeper);
    }

    @Bean
    @ConditionalOnMissingBean(OutboxPublisherPort.class)
    public OutboxPublisherPort outboxPublisherPort() {
        return new LoggingOutboxPublisher();
    }

    @Bean
    public WebhookSignatureVerifier webhookSignatureVerifier(GatewayProperties props, Clock clock) {
        return new WebhookSignatureVerifier(props.webhookSecret(), props.signatureTolerance(), clock);
    }

    @Bean
    public WebhookPayloadParser webhookPayloadParser() {
        return new WebhookPayloadParser(JsonMapper.builder().build());
    }
}

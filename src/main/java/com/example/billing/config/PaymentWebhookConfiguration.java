package com.example.billing.config;

import com.example.billing.application.InvoiceRepository;
import com.example.billing.application.PaymentGatewayEventRepository;
import com.example.billing.application.PaymentRepository;
import com.example.billing.application.PaymentSettlementSteps;
import com.example.billing.application.PaymentWebhookService;
import com.example.billing.application.WebhookPayloadParser;
import com.example.billing.application.WebhookSignatureVerifier;
import com.example.billing.application.WebhookTransactionSteps;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires webhook verification, deduplication, and payment settlement orchestration.
 */
@Configuration
public class PaymentWebhookConfiguration {

    private final Clock clock;

    public PaymentWebhookConfiguration(Clock clock) {
        this.clock = clock;
    }

    @Bean
    public WebhookTransactionSteps webhookTransactionSteps(
            PaymentGatewayEventRepository gatewayEvents,
            PaymentRepository payments,
            InvoiceRepository invoices,
            PaymentSettlementSteps settlement
    ) {
        return new WebhookTransactionSteps(gatewayEvents, payments, invoices, settlement, clock);
    }

    @Bean
    public PaymentWebhookService paymentWebhookService(
            WebhookSignatureVerifier signatureVerifier,
            WebhookPayloadParser payloadParser,
            WebhookTransactionSteps txSteps
    ) {
        return new PaymentWebhookService(signatureVerifier, payloadParser, txSteps);
    }
}

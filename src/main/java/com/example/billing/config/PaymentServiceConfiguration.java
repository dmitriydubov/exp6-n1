package com.example.billing.config;

import com.example.billing.application.AuditService;
import com.example.billing.application.GatewayEventRepository;
import com.example.billing.application.GatewayRetryRunner;
import com.example.billing.application.IdGenerator;
import com.example.billing.application.InvoiceRepository;
import com.example.billing.application.OutboxEventRepository;
import com.example.billing.application.PaymentGatewayPort;
import com.example.billing.application.PaymentRepository;
import com.example.billing.application.PaymentService;
import com.example.billing.application.PaymentTxWriter;
import com.example.billing.application.RefundRepository;
import com.example.billing.application.RefundService;
import com.example.billing.application.RefundTxWriter;
import com.example.billing.application.WebhookTxWriter;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires transactional writers and application services for payments, refunds, and webhooks.
 */
@Configuration
public class PaymentServiceConfiguration {

    private final InvoiceRepository invoices;
    private final PaymentRepository payments;
    private final RefundRepository refunds;
    private final Clock clock;

    public PaymentServiceConfiguration(
            InvoiceRepository invoices,
            PaymentRepository payments,
            RefundRepository refunds,
            Clock clock
    ) {
        this.invoices = invoices;
        this.payments = payments;
        this.refunds = refunds;
        this.clock = clock;
    }

    @Bean
    public PaymentTxWriter paymentTxWriter(
            OutboxEventRepository outbox, AuditService audit, IdGenerator ids) {
        return new PaymentTxWriter(invoices, payments, outbox, audit, ids, clock);
    }

    @Bean
    public PaymentService paymentService(
            PaymentTxWriter txWriter, PaymentGatewayPort gateway, GatewayRetryRunner retryRunner) {
        return new PaymentService(txWriter, gateway, retryRunner, invoices, payments);
    }

    @Bean
    public RefundTxWriter refundTxWriter(
            OutboxEventRepository outbox, AuditService audit, IdGenerator ids) {
        return new RefundTxWriter(payments, refunds, outbox, audit, ids, clock);
    }

    @Bean
    public RefundService refundService(
            RefundTxWriter txWriter, PaymentGatewayPort gateway, GatewayRetryRunner retryRunner) {
        return new RefundService(txWriter, gateway, retryRunner, payments, refunds);
    }

    @Bean
    public WebhookTxWriter webhookTxWriter(
            GatewayEventRepository gatewayEvents, PaymentTxWriter paymentTxWriter) {
        return new WebhookTxWriter(gatewayEvents, invoices, payments, paymentTxWriter, clock);
    }
}

package com.example.billing.config;

import com.example.billing.adapter.scheduling.OutboxPublishScheduler;
import com.example.billing.adapter.scheduling.PaymentReconcileScheduler;
import com.example.billing.application.OutboxEventRepository;
import com.example.billing.application.OutboxPublisherPort;
import com.example.billing.application.OutboxService;
import com.example.billing.application.OutboxTxWriter;
import com.example.billing.application.PaymentGatewayPort;
import com.example.billing.application.PaymentTxWriter;
import com.example.billing.application.ReconcileService;
import com.example.billing.application.RefundTxWriter;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Wires reconciliation, outbox publishing services, and scheduled background triggers.
 */
@Configuration
@EnableScheduling
public class PaymentJobConfiguration {

    private final OutboxEventRepository outbox;
    private final Clock clock;

    public PaymentJobConfiguration(OutboxEventRepository outbox, Clock clock) {
        this.outbox = outbox;
        this.clock = clock;
    }

    @Bean
    public ReconcileService reconcileService(
            PaymentGatewayPort gateway,
            PaymentTxWriter paymentTxWriter,
            RefundTxWriter refundTxWriter,
            PaymentProperties props
    ) {
        return new ReconcileService(gateway, paymentTxWriter, refundTxWriter, props.stuckAfter(), clock);
    }

    @Bean
    public OutboxTxWriter outboxTxWriter() {
        return new OutboxTxWriter(outbox, clock);
    }

    @Bean
    public OutboxService outboxService(OutboxPublisherPort publisher, OutboxTxWriter outboxTxWriter) {
        return new OutboxService(outbox, publisher, outboxTxWriter);
    }

    @Bean
    public PaymentReconcileScheduler paymentReconcileScheduler(ReconcileService reconcileService) {
        return new PaymentReconcileScheduler(reconcileService);
    }

    @Bean
    public OutboxPublishScheduler outboxPublishScheduler(OutboxService outboxService) {
        return new OutboxPublishScheduler(outboxService);
    }
}

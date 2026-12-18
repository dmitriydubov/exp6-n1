package com.example.billing.config;

import com.example.billing.adapter.scheduling.OutboxPublishScheduler;
import com.example.billing.adapter.scheduling.ReconciliationScheduler;
import com.example.billing.application.GatewayOperationRunner;
import com.example.billing.application.OutboxEventPublisher;
import com.example.billing.application.OutboxEventRepository;
import com.example.billing.application.OutboxService;
import com.example.billing.application.OutboxTransactionSteps;
import com.example.billing.application.PaymentRepository;
import com.example.billing.application.PaymentSettlementSteps;
import com.example.billing.application.ReconciliationService;
import com.example.billing.application.ReconciliationTargets;
import com.example.billing.application.RefundRepository;
import com.example.billing.application.RefundSettlementSteps;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Wires outbox publishing, reconciliation services, and scheduled background jobs.
 */
@Configuration
@EnableScheduling
public class PaymentSchedulingConfiguration {

    @Bean
    public ReconciliationTargets reconciliationTargets(
            PaymentRepository payments,
            RefundRepository refunds,
            PaymentSettlementSteps paymentSteps,
            RefundSettlementSteps refundSteps
    ) {
        return new ReconciliationTargets(payments, refunds, paymentSteps, refundSteps);
    }

    @Bean
    public ReconciliationService reconciliationService(
            ReconciliationTargets targets,
            GatewayOperationRunner gatewayRunner,
            PaymentProperties paymentProperties,
            Clock clock
    ) {
        return new ReconciliationService(targets, gatewayRunner, paymentProperties.stuckAfter(), clock);
    }

    @Bean
    public OutboxTransactionSteps outboxTransactionSteps(OutboxEventRepository outbox, Clock clock) {
        return new OutboxTransactionSteps(outbox, clock);
    }

    @Bean
    public OutboxService outboxService(
            OutboxEventRepository outbox,
            OutboxEventPublisher publisher,
            OutboxTransactionSteps txSteps
    ) {
        return new OutboxService(outbox, publisher, txSteps);
    }

    @Bean
    public ReconciliationScheduler reconciliationScheduler(ReconciliationService reconciliation) {
        return new ReconciliationScheduler(reconciliation);
    }

    @Bean
    public OutboxPublishScheduler outboxPublishScheduler(OutboxService outboxService) {
        return new OutboxPublishScheduler(outboxService);
    }
}

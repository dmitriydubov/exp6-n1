package com.example.billing.config;

import com.example.billing.application.AuditService;
import com.example.billing.application.GatewayOperationRunner;
import com.example.billing.application.IdGenerator;
import com.example.billing.application.InvoiceRepository;
import com.example.billing.application.InvoiceService;
import com.example.billing.application.OutboxEventRepository;
import com.example.billing.application.OutboxPayloadSerializer;
import com.example.billing.application.PaymentRepository;
import com.example.billing.application.PaymentService;
import com.example.billing.application.PaymentSettlementSteps;
import com.example.billing.application.RefundRepository;
import com.example.billing.application.RefundService;
import com.example.billing.application.RefundSettlementSteps;
import com.example.billing.application.SettlementJournal;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires payment and refund application services, settlement journal, and transactional step beans.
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
    public SettlementJournal settlementJournal(
            OutboxEventRepository outbox,
            OutboxPayloadSerializer serializer,
            AuditService auditService,
            IdGenerator ids
    ) {
        return new SettlementJournal(outbox, serializer, auditService, ids);
    }

    @Bean
    public PaymentSettlementSteps paymentSettlementSteps(SettlementJournal journal) {
        return new PaymentSettlementSteps(invoices, payments, journal, clock);
    }

    @Bean
    public RefundSettlementSteps refundSettlementSteps(SettlementJournal journal) {
        return new RefundSettlementSteps(payments, refunds, journal, clock);
    }

    @Bean
    public PaymentService paymentService(
            PaymentSettlementSteps settlement,
            InvoiceService invoiceService,
            GatewayOperationRunner runner
    ) {
        return new PaymentService(settlement, payments, invoiceService, runner);
    }

    @Bean
    public RefundService refundService(
            RefundSettlementSteps settlement,
            PaymentService paymentService,
            GatewayOperationRunner runner
    ) {
        return new RefundService(settlement, paymentService, refunds, runner);
    }
}

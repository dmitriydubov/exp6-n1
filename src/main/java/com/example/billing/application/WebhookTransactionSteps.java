package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentGatewayEvent;
import java.time.Clock;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Transactional step that deduplicates webhook events and applies payment transitions atomically.
 */
public class WebhookTransactionSteps {

    private final PaymentGatewayEventRepository gatewayEvents;
    private final PaymentRepository payments;
    private final InvoiceRepository invoices;
    private final PaymentSettlementSteps settlement;
    private final Clock clock;

    public WebhookTransactionSteps(
            PaymentGatewayEventRepository gatewayEvents,
            PaymentRepository payments,
            InvoiceRepository invoices,
            PaymentSettlementSteps settlement,
            Clock clock
    ) {
        this.gatewayEvents = gatewayEvents;
        this.payments = payments;
        this.invoices = invoices;
        this.settlement = settlement;
        this.clock = clock;
    }

    @Transactional
    public WebhookResult processVerified(ParsedWebhookEvent event) {
        PaymentGatewayEvent stored = new PaymentGatewayEvent(
                event.eventId(), event.rawType(), event.merchantReference(),
                event.chargeId(), event.occurredAt(), clock.instant());
        if (!gatewayEvents.insertIfAbsent(stored)) {
            return new WebhookResult(event.eventId(), WebhookOutcome.DUPLICATE);
        }
        Optional<Payment> lookup = payments.findById(event.merchantReference());
        if (lookup.isEmpty()) {
            return new WebhookResult(event.eventId(), WebhookOutcome.UNKNOWN_PAYMENT);
        }
        return lockAndApply(lookup.get().invoiceId(), event);
    }

    private WebhookResult lockAndApply(String invoiceId, ParsedWebhookEvent event) {
        Invoice invoice = SettlementSupport.requireFound(invoices.findByIdForUpdate(invoiceId), invoiceId);
        Payment current = SettlementSupport.requireFound(
                payments.findById(event.merchantReference()), event.merchantReference());
        boolean applied = settlement.applyWebhookTransition(invoice, current, event);
        WebhookOutcome outcome = applied ? WebhookOutcome.APPLIED : WebhookOutcome.ALREADY_FINAL;
        return new WebhookResult(event.eventId(), outcome);
    }
}

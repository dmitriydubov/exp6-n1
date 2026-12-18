package com.example.billing.application;

import com.example.billing.domain.GatewayWebhookEvent;
import com.example.billing.domain.Payment;
import com.example.billing.domain.WebhookEventType;
import com.example.billing.domain.WebhookOutcomeKind;
import java.time.Clock;
import java.util.Optional;
import org.springframework.transaction.annotation.Transactional;

/**
 * Deduplicates and applies verified payment gateway webhook events in a single transaction.
 */
public class WebhookTxWriter {

    private final GatewayEventRepository gatewayEvents;
    private final InvoiceRepository invoices;
    private final PaymentRepository payments;
    private final PaymentTxWriter paymentTxWriter;
    private final Clock clock;

    public WebhookTxWriter(
            GatewayEventRepository gatewayEvents,
            InvoiceRepository invoices,
            PaymentRepository payments,
            PaymentTxWriter paymentTxWriter,
            Clock clock
    ) {
        this.gatewayEvents = gatewayEvents;
        this.invoices = invoices;
        this.payments = payments;
        this.paymentTxWriter = paymentTxWriter;
        this.clock = clock;
    }

    @Transactional
    public WebhookResult processEvent(WebhookCommand cmd) {
        GatewayWebhookEvent record = new GatewayWebhookEvent(cmd.eventId(), cmd.type().wireValue(),
                cmd.merchantReference(), cmd.chargeId(), cmd.occurredAt(), clock.instant());
        if (!gatewayEvents.insertIfAbsent(record)) {
            return new WebhookResult(cmd.eventId(), WebhookOutcomeKind.DUPLICATE);
        }
        Optional<Payment> found = payments.findById(cmd.merchantReference());
        if (found.isEmpty()) {
            return new WebhookResult(cmd.eventId(), WebhookOutcomeKind.UNKNOWN_PAYMENT);
        }
        return applyToPayment(cmd, found.get());
    }

    private WebhookResult applyToPayment(WebhookCommand cmd, Payment initial) {
        invoices.findByIdForUpdate(initial.invoiceId()).orElseThrow();
        return new WebhookResult(cmd.eventId(), applyPendingWebhook(cmd, initial.id()));
    }

    private WebhookOutcomeKind applyPendingWebhook(WebhookCommand cmd, String paymentId) {
        boolean applied = cmd.type() == WebhookEventType.CHARGE_SUCCEEDED
                ? paymentTxWriter.settleAsyncSucceeded(paymentId, cmd.chargeId(), cmd.occurredAt())
                : paymentTxWriter.settleAsyncFailed(paymentId, cmd.chargeId(), cmd.declineReason());
        return applied ? WebhookOutcomeKind.APPLIED : WebhookOutcomeKind.ALREADY_FINAL;
    }
}

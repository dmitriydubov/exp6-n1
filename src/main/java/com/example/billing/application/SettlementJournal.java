package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;
import java.time.Instant;

/**
 * Writes transactional outbox events and matching audit entries for payment and refund settlements.
 */
public class SettlementJournal {

    private final OutboxEventRepository outbox;
    private final OutboxPayloadSerializer serializer;
    private final AuditService audit;
    private final IdGenerator ids;

    public SettlementJournal(
            OutboxEventRepository outbox,
            OutboxPayloadSerializer serializer,
            AuditService audit,
            IdGenerator ids
    ) {
        this.outbox = outbox;
        this.serializer = serializer;
        this.audit = audit;
        this.ids = ids;
    }

    public void recordInvoicePaid(Invoice invoice, Payment payment, Instant paidAt, Instant now) {
        appendOutbox(new OutboxTarget("INVOICE", invoice.id(), "INVOICE_PAID"),
                serializer.serializeInvoicePaid(invoice, payment.id(), paidAt), now);
        audit.append("PAYMENT", payment.id(), "PAYMENT_SUCCEEDED",
                "invoiceId=" + invoice.id() + ",amount=" + payment.amount() + ",chargeId=" + payment.chargeId());
        audit.append("INVOICE", invoice.id(), "INVOICE_PAID", "total=" + invoice.total());
    }

    public void recordPaymentFailed(Payment payment, Instant now) {
        appendOutbox(new OutboxTarget("PAYMENT", payment.id(), "PAYMENT_FAILED"),
                serializer.serializePaymentFailed(payment), now);
    }

    public void recordPaymentRefunded(Payment payment, Refund refund, Instant now) {
        appendOutbox(new OutboxTarget("PAYMENT", payment.id(), "PAYMENT_REFUNDED"),
                serializer.serializePaymentRefunded(payment, refund), now);
        audit.append("PAYMENT", payment.id(), "PAYMENT_REFUNDED",
                "refundId=" + refund.id() + ",amount=" + refund.amount()
                        + ",refundedTotal=" + payment.refundedAmount());
    }

    public String nextId() {
        return ids.nextId();
    }

    private void appendOutbox(OutboxTarget target, String payload, Instant now) {
        outbox.insert(new OutboxEvent(
                ids.nextId(), 0L, target.aggregateType(), target.aggregateId(), target.eventType(), payload, now, null));
    }

    private record OutboxTarget(String aggregateType, String aggregateId, String eventType) {
    }
}

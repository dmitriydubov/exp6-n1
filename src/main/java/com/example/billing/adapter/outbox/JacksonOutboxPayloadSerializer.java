package com.example.billing.adapter.outbox;

import com.example.billing.application.OutboxPayloadSerializer;
import com.example.billing.domain.Invoice;
import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;
import java.time.Instant;
import tools.jackson.databind.json.JsonMapper;

/**
 * Serializes outbox domain events into canonical JSON payloads.
 */
public class JacksonOutboxPayloadSerializer implements OutboxPayloadSerializer {

    private final JsonMapper jsonMapper;

    public JacksonOutboxPayloadSerializer(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    public String serializeInvoicePaid(Invoice invoice, String paymentId, Instant paidAt) {
        return jsonMapper.writeValueAsString(new InvoicePaidPayload(
                invoice.id(),
                invoice.accountId(),
                invoice.subscriptionId(),
                paymentId,
                invoice.total().toString(),
                paidAt.toString()
        ));
    }

    @Override
    public String serializePaymentFailed(Payment payment) {
        return jsonMapper.writeValueAsString(new PaymentFailedPayload(
                payment.id(),
                payment.invoiceId(),
                payment.failureReason()
        ));
    }

    @Override
    public String serializePaymentRefunded(Payment payment, Refund refund) {
        return jsonMapper.writeValueAsString(new PaymentRefundedPayload(
                payment.id(),
                refund.id(),
                refund.amount().toString(),
                payment.refundedAmount().toString()
        ));
    }

    private record InvoicePaidPayload(
            String invoiceId,
            String accountId,
            String subscriptionId,
            String paymentId,
            String amount,
            String paidAt
    ) {
    }

    private record PaymentFailedPayload(String paymentId, String invoiceId, String reason) {
    }

    private record PaymentRefundedPayload(String paymentId, String refundId, String amount, String refundedTotal) {
    }
}

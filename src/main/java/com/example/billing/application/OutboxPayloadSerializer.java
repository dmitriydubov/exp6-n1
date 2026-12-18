package com.example.billing.application;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;
import java.time.Instant;

public interface OutboxPayloadSerializer {

    String serializeInvoicePaid(Invoice invoice, String paymentId, Instant paidAt);

    String serializePaymentFailed(Payment payment);

    String serializePaymentRefunded(Payment payment, Refund refund);
}

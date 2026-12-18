package com.example.billing.application;

import com.example.billing.domain.Money;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.Payment;
import com.example.billing.domain.Refund;
import java.time.Instant;
import java.util.Locale;

/**
 * Formats RFC 8259 JSON payloads for outbox events without framework coupling.
 */
public final class OutboxPayloads {

    private static final int CONTROL_CHAR_LIMIT = 0x20;

    private OutboxPayloads() {
    }

    public static String invoicePaid(String subscriptionId, Payment payment, Instant paidAt) {
        return "{\"invoiceId\":\"" + escape(payment.invoiceId())
                + "\",\"accountId\":\"" + escape(payment.accountId())
                + "\",\"subscriptionId\":\"" + escape(subscriptionId)
                + "\",\"paymentId\":\"" + escape(payment.id())
                + "\",\"amount\":\"" + payment.amount()
                + "\",\"paidAt\":\"" + paidAt + "\"}";
    }

    public static String paymentFailed(String paymentId, String invoiceId, String reason) {
        return "{\"paymentId\":\"" + escape(paymentId)
                + "\",\"invoiceId\":\"" + escape(invoiceId)
                + "\",\"reason\":\"" + escape(reason) + "\"}";
    }

    public static String paymentRefunded(String paymentId, String refundId, Money amount, Money refundedTotal) {
        return "{\"paymentId\":\"" + escape(paymentId)
                + "\",\"refundId\":\"" + escape(refundId)
                + "\",\"amount\":\"" + amount
                + "\",\"refundedTotal\":\"" + refundedTotal + "\"}";
    }

    public static OutboxEvent paymentRefundedEvent(String id, Payment payment, Refund refund, Instant now) {
        String payload = paymentRefunded(payment.id(), refund.id(), refund.amount(), payment.refundedAmount());
        return new OutboxEvent(id, "PAYMENT", payment.id(), "PAYMENT_REFUNDED", payload, now);
    }

    private static String escape(String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length(); i++) {
            appendEscaped(sb, raw.charAt(i));
        }
        return sb.toString();
    }

    private static void appendEscaped(StringBuilder sb, char ch) {
        switch (ch) {
            case '"' -> sb.append("\\\"");
            case '\\' -> sb.append("\\\\");
            case '\n' -> sb.append("\\n");
            case '\r' -> sb.append("\\r");
            case '\t' -> sb.append("\\t");
            default -> appendPlainOrControl(sb, ch);
        }
    }

    private static void appendPlainOrControl(StringBuilder sb, char ch) {
        if (ch < CONTROL_CHAR_LIMIT) {
            sb.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
            return;
        }
        sb.append(ch);
    }
}

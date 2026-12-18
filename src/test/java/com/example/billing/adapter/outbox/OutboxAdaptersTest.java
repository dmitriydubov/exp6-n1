package com.example.billing.adapter.outbox;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Invoice;
import com.example.billing.domain.InvoiceKind;
import com.example.billing.domain.InvoiceStatus;
import com.example.billing.domain.Money;
import com.example.billing.domain.OutboxEvent;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentFailure;
import com.example.billing.domain.PaymentPolicy;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundDraft;
import com.example.billing.domain.RefundPolicy;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@ExtendWith(OutputCaptureExtension.class)
class OutboxAdaptersTest {

    private static final Instant T0 = Instant.parse("2027-03-10T12:00:00Z");

    @Test
    @DisplayName("AC-30, AC-31: serializes exact outbox payloads and logs event metadata on publish")
    void serializesPayloadsAndLogsOnPublish(CapturedOutput output) {
        JsonMapper mapper = JsonMapper.builder().build();
        JacksonOutboxPayloadSerializer serializer = new JacksonOutboxPayloadSerializer(mapper);
        Invoice invoice = new Invoice("inv-1", "sub-1", "acc-1", InvoiceKind.RECURRING,
                LocalDate.of(2027, 3, 1), LocalDate.of(2027, 4, 1), List.of(),
                Money.parse("120.50"), Money.parse("120.50"), InvoiceStatus.PAID, T0, T0);
        Payment pending = PaymentPolicy.createPending("pay-1", invoice, "k1", T0);

        JsonNode paidJson = mapper.readTree(serializer.serializeInvoicePaid(invoice, "pay-1", T0));
        assertEquals(6, paidJson.size());
        assertEquals("inv-1", paidJson.get("invoiceId").asString());
        assertEquals("acc-1", paidJson.get("accountId").asString());
        assertEquals("sub-1", paidJson.get("subscriptionId").asString());
        assertEquals("pay-1", paidJson.get("paymentId").asString());
        assertEquals("120.50", paidJson.get("amount").asString());
        assertEquals("2027-03-10T12:00:00Z", paidJson.get("paidAt").asString());

        Payment failed = PaymentPolicy.markFailed(pending, new PaymentFailure("ch_1", "DECLINED:x", 1), T0);
        JsonNode failedJson = mapper.readTree(serializer.serializePaymentFailed(failed));
        assertEquals(3, failedJson.size());
        assertEquals("pay-1", failedJson.get("paymentId").asString());
        assertEquals("inv-1", failedJson.get("invoiceId").asString());
        assertEquals("DECLINED:x", failedJson.get("reason").asString());

        Payment refunded = PaymentPolicy.applyRefund(
                PaymentPolicy.markSucceeded(pending, "ch_1", 1, T0), Money.parse("30.00"), T0);
        Refund ref = RefundPolicy.markSucceeded(
                RefundPolicy.createPending(new RefundDraft("ref-1", "pay-1", "rk1", Money.parse("30.00"), T0)),
                "re_1", T0);
        JsonNode refJson = mapper.readTree(serializer.serializePaymentRefunded(refunded, ref));
        assertEquals(4, refJson.size());
        assertEquals("pay-1", refJson.get("paymentId").asString());
        assertEquals("ref-1", refJson.get("refundId").asString());
        assertEquals("30.00", refJson.get("amount").asString());
        assertEquals("30.00", refJson.get("refundedTotal").asString());

        LoggingOutboxPublisher publisher = new LoggingOutboxPublisher();
        publisher.publish(new OutboxEvent("evt-1", 7L, "INVOICE", "inv-1", "INVOICE_PAID", paidJson.toString(), T0, null));
        String logs = output.getOut();
        assertTrue(logs.contains("evt-1"));
        assertTrue(logs.contains("INVOICE_PAID"));
        assertTrue(logs.contains("inv-1"));
    }
}

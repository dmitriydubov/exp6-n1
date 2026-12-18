package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.example.billing.adapter.web.PaymentIntegrationTestSupport.StubReply;
import com.example.billing.application.AuditEventRepository;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@Tag("no-mutate")
class PaymentRollbackIntegrationTest extends PaymentIntegrationBase {

    @MockitoSpyBean
    AuditEventRepository auditRepository;

    @AfterEach
    void resetSpy() {
        reset(auditRepository);
    }

    @Test
    @DisplayName("AC-36: failure on final audit write rolls back payment, invoice, outbox, webhook, and refund atomically")
    @Tag("risk-atomicity")
    void rollsBackEntireSettlementOnFinalAuditWriteFailure() throws Exception {
        InvoiceFixture f1 = createOpenInvoice();
        doThrow(new IllegalStateException("audit boom"))
                .when(auditRepository).append(argThat(e -> e != null && "INVOICE_PAID".equals(e.eventType())));

        HttpReply failedDirect = post("/api/invoices/" + f1.invoiceId() + "/payments", "{\"idempotencyKey\":\"p-direct\"}");
        assertEquals(500, failedDirect.status());
        String p1Id = get("/api/invoices/" + f1.invoiceId() + "/payments").json().get(0).get("id").asString();
        assertEquals("PENDING", get("/api/payments/" + p1Id).json().get("status").asString());
        assertEquals("OPEN", get("/api/invoices/" + f1.invoiceId()).json().get("status").asString());
        assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM outbox_events").query(Long.class).single());
        assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM audit_events WHERE event_type IN ('PAYMENT_SUCCEEDED','INVOICE_PAID')")
                .query(Long.class).single());

        byte[] whBody = ("{\"eventId\":\"evt_rb\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_rb\","
                + "\"merchantReference\":\"" + p1Id + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}")
                .getBytes(StandardCharsets.UTF_8);
        assertEquals(500, postWebhook(signDefault(whBody), whBody, "application/json").status());
        assertEquals("PENDING", get("/api/payments/" + p1Id).json().get("status").asString());
        assertEquals("OPEN", get("/api/invoices/" + f1.invoiceId()).json().get("status").asString());
        assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM payment_gateway_events").query(Long.class).single());
        assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM outbox_events").query(Long.class).single());

        clock.set(Instant.parse("2027-03-10T12:20:00Z"));
        assertEquals(500, post("/api/payments/reconcile", "").status());
        assertEquals("PENDING", get("/api/payments/" + p1Id).json().get("status").asString());
        assertEquals("OPEN", get("/api/invoices/" + f1.invoiceId()).json().get("status").asString());
        assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM outbox_events").query(Long.class).single());

        reset(auditRepository);
        clock.reset();
        HttpReply retryWebhook = postWebhook(signDefault(whBody), whBody, "application/json");
        assertEquals(200, retryWebhook.status());
        assertEquals("APPLIED", retryWebhook.json().get("outcome").asString());
        assertEquals("SUCCEEDED", get("/api/payments/" + p1Id).json().get("status").asString());
        assertEquals("PAID", get("/api/invoices/" + f1.invoiceId()).json().get("status").asString());

        doThrow(new IllegalStateException("refund audit boom"))
                .when(auditRepository).append(argThat(e -> e != null && "PAYMENT_REFUNDED".equals(e.eventType())));
        HttpReply failedRefund = post("/api/payments/" + p1Id + "/refunds",
                "{\"idempotencyKey\":\"r-rb\",\"amount\":\"30.00\"}");
        assertEquals(500, failedRefund.status());
        assertEquals("0.00", get("/api/payments/" + p1Id).json().get("refundedAmount").asString());
        assertEquals("SUCCEEDED", get("/api/payments/" + p1Id).json().get("status").asString());
        assertEquals("PENDING", get("/api/payments/" + p1Id + "/refunds").json().get(0).get("status").asString());
        assertEquals(0, jdbc.sql("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'PAYMENT_REFUNDED'")
                .query(Long.class).single());

        reset(auditRepository);
        clock.set(Instant.parse("2027-03-10T12:20:00Z"));
        STUB.enqueueRefundGet(StubReply.ok(200, "{\"refundId\":\"re_rb\",\"status\":\"SUCCEEDED\"}"));
        HttpReply reconciled = post("/api/payments/reconcile", "");
        assertEquals(200, reconciled.status());
        assertEquals(1, reconciled.json().get("succeeded").asInt());
        assertEquals("30.00", get("/api/payments/" + p1Id).json().get("refundedAmount").asString());
        assertEquals("SUCCEEDED", get("/api/payments/" + p1Id + "/refunds").json().get(0).get("status").asString());
    }
}

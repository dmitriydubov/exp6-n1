package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import com.example.billing.application.AuditEventRepository;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

@Tag("no-mutate")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(PaymentIntegrationBase.IntegrationTestConfig.class)
class RollbackApiTest extends PaymentIntegrationBase {

    @MockitoSpyBean
    private AuditEventRepository auditEventRepository;

    @Test
    @DisplayName("AC-36: сбой на последней записи аудита откатывает весь транзакционный шаг итога и вебхука")
    @Tag("risk-atomicity")
    void rollsBackEntireOutcomeTransactionWhenFinalAuditWriteFails() throws Exception {
        SeededInvoice seeded = seedStandardInvoice();
        doThrow(new IllegalStateException("audit boom"))
                .when(auditEventRepository)
                .append(argThat(e -> e != null && "INVOICE_PAID".equals(e.eventType())));

        ApiReply charge500 = postJson("/api/invoices/" + seeded.invoiceId() + "/payments",
                "{\"idempotencyKey\":\"pay-1\"}");
        assertEquals(500, charge500.status());
        String payId = getJson("/api/invoices/" + seeded.invoiceId() + "/payments")
                .json().get(0).get("id").asString();
        assertEquals("PENDING", getJson("/api/payments/" + payId).json().get("status").asString());
        assertEquals("OPEN", getJson("/api/invoices/" + seeded.invoiceId()).json().get("status").asString());
        assertEquals(0L, jdbc.sql("SELECT COUNT(*) FROM outbox_events").query(Long.class).single());
        assertEquals(0, getJson("/api/audit-events?entityType=PAYMENT&entityId=" + payId).json().size());

        byte[] wh = ("{\"eventId\":\"evt_rb\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_rb\","
                + "\"merchantReference\":\"" + payId + "\",\"occurredAt\":\"2027-03-10T11:59:00Z\"}")
                .getBytes(StandardCharsets.UTF_8);
        assertEquals(500, postSignedWebhook(DEFAULT_SECRET, "1804680000", wh).status());
        assertEquals("PENDING", getJson("/api/payments/" + payId).json().get("status").asString());
        assertEquals(0L, jdbc.sql("SELECT COUNT(*) FROM payment_gateway_events").query(Long.class).single());

        testClock.setInstant(Instant.parse("2027-03-10T12:15:00Z"));
        assertEquals(500, postJson("/api/payments/reconcile", "").status());
        assertEquals("PENDING", getJson("/api/payments/" + payId).json().get("status").asString());

        reset(auditEventRepository);
        testClock.setInstant(T0);
        assertEquals("APPLIED", postSignedWebhook(DEFAULT_SECRET, "1804680000", wh).json().get("outcome").asString());
        assertEquals("PAID", getJson("/api/invoices/" + seeded.invoiceId()).json().get("status").asString());

        doThrow(new IllegalStateException("refund audit boom"))
                .when(auditEventRepository)
                .append(argThat(e -> e != null && "PAYMENT_REFUNDED".equals(e.eventType())));
        assertEquals(500, postJson("/api/payments/" + payId + "/refunds",
                "{\"idempotencyKey\":\"ref-rb\",\"amount\":\"25.00\"}").status());
        assertEquals("0.00", getJson("/api/payments/" + payId).json().get("refundedAmount").asString());
        assertEquals("PENDING", getJson("/api/payments/" + payId + "/refunds").json().get(0).get("status").asString());

        reset(auditEventRepository);
        testClock.setInstant(Instant.parse("2027-03-10T12:15:00Z"));
        assertEquals(1, postJson("/api/payments/reconcile", "").json().get("succeeded").asInt());
        assertEquals("25.00", getJson("/api/payments/" + payId).json().get("refundedAmount").asString());
    }
}

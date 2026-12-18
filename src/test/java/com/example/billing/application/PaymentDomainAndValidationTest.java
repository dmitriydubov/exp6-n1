package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Money;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;
import com.example.billing.domain.WebhookEventType;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class PaymentDomainAndValidationTest {

    private static final Instant T0 = Instant.parse("2027-03-10T12:00:00Z");

    @Test
    @Tag("risk-state")
    @Tag("risk-money")
    void domainModelsTransitionCleanly() {
        Payment pending = new Payment("p-1", "inv-1", "acc-1", "k-1", Money.parse("120.50"), T0);
        assertEquals(PaymentStatus.PENDING, pending.status());
        assertEquals("0.00", pending.refundedAmount().toString());
        assertFalse(pending.status().isRefundable());

        Instant t1 = T0.plusSeconds(5);
        Payment attempted = pending.withPendingAttempt("ch_0", 1, t1);
        assertEquals(PaymentStatus.PENDING, attempted.status());
        assertEquals("ch_0", attempted.chargeId());
        assertEquals(1, attempted.attempts());

        Payment succeeded = pending.markSucceeded("ch_1", 2, t1);
        assertEquals(PaymentStatus.SUCCEEDED, succeeded.status());
        assertTrue(succeeded.status().isRefundable());
        assertNull(succeeded.failureReason());

        Payment partial = succeeded.applyRefund(Money.parse("30.00"), t1.plusSeconds(1));
        assertEquals(PaymentStatus.PARTIALLY_REFUNDED, partial.status());
        assertTrue(partial.status().isRefundable());
        assertEquals("30.00", partial.refundedAmount().toString());

        Payment full = partial.applyRefund(Money.parse("90.50"), t1.plusSeconds(2));
        assertEquals(PaymentStatus.REFUNDED, full.status());
        assertFalse(full.status().isRefundable());

        Payment failed = pending.markFailed("ch_f", "DECLINED:card", 1, t1);
        assertEquals(PaymentStatus.FAILED, failed.status());
        assertFalse(failed.status().isRefundable());
        assertEquals("DECLINED:card", failed.failureReason());

        Refund refPending = new Refund("r-1", "p-1", "rk-1", Money.parse("30.00"), T0);
        assertEquals(RefundStatus.PENDING, refPending.status());
        assertEquals(RefundStatus.SUCCEEDED, refPending.markSucceeded("re_1", t1).status());
        assertEquals("FAILED", refPending.markFailed("re_2", "FAILED", t1).failureReason());
        assertEquals(WebhookEventType.CHARGE_SUCCEEDED, WebhookEventType.fromWire("charge.succeeded").orElseThrow());
        assertEquals("charge.succeeded", WebhookEventType.CHARGE_SUCCEEDED.wireValue());
        assertEquals(WebhookEventType.CHARGE_DECLINED, WebhookEventType.fromWire("charge.declined").orElseThrow());
        assertEquals("charge.declined", WebhookEventType.CHARGE_DECLINED.wireValue());
        assertTrue(WebhookEventType.fromWire("charge.refunded").isEmpty());
        assertEquals("DECLINED:", GatewayStatusOutcome.declined("ch_1", null).failureReason());
        assertEquals("DECLINED:x", GatewayStatusOutcome.declined("ch_1", "x").failureReason());
    }

    @Test
    @DisplayName("AC-26: валидация суммы возврата и защита от дорогих чисел")
    @Tag("risk-input-cost")
    @Tag("risk-storage")
    @Tag("risk-money")
    void validatesRefundAmountAndRejectsExpensiveInputsFast() {
        assertEquals(Money.parse("0.01"), RefundAmountValidator.requireRefundAmount("0.01", "amount"));
        assertEquals(Money.parse("30.00"), RefundAmountValidator.requireRefundAmount(" 30 ", "amount"));
        assertEquals(Money.parse("999999999999.99"),
                RefundAmountValidator.requireRefundAmount("999999999999.99", "amount"));
        assertEquals(Money.parse("100000000000.00"),
                RefundAmountValidator.requireRefundAmount("1E+11", "amount"));

        for (String bad : List.of("", "   ", "0.00", "-0.00", "-1.00", "30.001", "abc",
                "1E+20000000", "1E-20000000", "1E+12", "1000000000000.00", "9".repeat(65))) {
            long start = System.nanoTime();
            BillingException ex = assertThrows(BillingException.class,
                    () -> RefundAmountValidator.requireRefundAmount(bad, "amount"));
            long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
            assertEquals("VALIDATION", ex.code());
            assertEquals("amount", ex.detail());
            assertTrue(elapsedMs < 1000L);
        }
        assertThrows(BillingException.class, () -> RefundAmountValidator.requireRefundAmount(null, "amount"));
    }

    @Test
    @DisplayName("AC-14, AC-15, AC-41: проверка подписи вебхука, вектор HMAC-SHA256 и неутечка секрета")
    @Tag("risk-input-cost")
    @Tag("risk-time")
    void verifiesWebhookSignatureFormatToleranceVectorAndDoesNotLeakSecret() {
        Clock fixedClock = Clock.fixed(T0, ZoneOffset.UTC);
        WebhookSignatureVerifier verifier = new WebhookSignatureVerifier("local-dev-secret", Duration.ofMinutes(5), fixedClock);
        byte[] vectorBody = ("{\"eventId\":\"evt_1\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_1\","
                + "\"merchantReference\":\"pay-1\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":null}")
                .getBytes(StandardCharsets.UTF_8);
        String vectorSig = "d453ef16060432e0a868a51533d1470ffe5ead7d75d6c9288fefd477a508e01e";

        verifier.verify("t=1804680000,v1=" + vectorSig, vectorBody);
        verifier.verify("t=1804680000,v1=" + verifier.computeHex("1804680000", new byte[0]), null);
        verifier.verify("t=1804679700,v1=" + verifier.computeHex("1804679700", vectorBody), vectorBody);
        verifier.verify("t=1804680300,v1=" + verifier.computeHex("1804680300", vectorBody), vectorBody);

        for (String malformed : List.of("garbage", "t=abc,v1=" + vectorSig, "v1=" + vectorSig + ",t=1804680000",
                "t=1804680000", "t=1804680000,v1=", "t=1804680000, v1=" + vectorSig, "x".repeat(4000))) {
            assertUnauthorized(verifier, malformed, vectorBody, "INVALID_SIGNATURE", "Gateway-Signature");
        }
        assertUnauthorized(verifier, null, vectorBody, "INVALID_SIGNATURE", "Gateway-Signature");

        for (String staleT : List.of("1804679699", "1804680301", "999999999999999999")) {
            assertUnauthorized(verifier, "t=" + staleT + ",v1=bad", vectorBody, "STALE_SIGNATURE", "t");
        }
        assertUnauthorized(verifier, "t=1804680000,v1=" + vectorSig.toUpperCase(), vectorBody, "INVALID_SIGNATURE", "v1");
        assertUnauthorized(verifier, "t=1804680000,v1=e" + vectorSig.substring(1), vectorBody, "INVALID_SIGNATURE", "v1");
    }

    private static void assertUnauthorized(
            WebhookSignatureVerifier verifier, String header, byte[] body, String code, String detail) {
        long start = System.nanoTime();
        BillingException ex = assertThrows(BillingException.class, () -> verifier.verify(header, body));
        long elapsedMs = (System.nanoTime() - start) / 1_000_000L;
        assertEquals(BillingException.Kind.UNAUTHORIZED, ex.kind());
        assertEquals(code, ex.code());
        assertEquals(detail, ex.detail());
        assertFalse(ex.getMessage().contains("local-dev-secret"));
        assertTrue(elapsedMs < 1000L);
    }

    @Test
    @DisplayName("AC-8: экспоненциальный отступ повторов через порт ожидания без движения Clock")
    @Tag("risk-time")
    void executesRetriesWithExponentialBackoffAndHandlesInterruption() {
        List<Duration> sleeps = new ArrayList<>();
        GatewayRetryRunner runner = new GatewayRetryRunner(
                new GatewayRetryPolicy(3, Duration.ofMillis(200)), d -> sleeps.add(d));
        GatewayRetryRunner.AttemptResult<GatewayChargeOutcome> exhausted =
                runner.execute(GatewayChargeOutcome::transientError, GatewayChargeOutcome::isTransient);
        assertEquals(3, exhausted.attempts());
        assertEquals(List.of(Duration.ofMillis(200), Duration.ofMillis(400)), sleeps);

        sleeps.clear();
        GatewayRetryRunner fiveAttempts = new GatewayRetryRunner(
                new GatewayRetryPolicy(5, Duration.ofMillis(100)), d -> sleeps.add(d));
        GatewayRetryRunner.AttemptResult<GatewayChargeOutcome> exhaustedFive =
                fiveAttempts.execute(GatewayChargeOutcome::transientError, GatewayChargeOutcome::isTransient);
        assertEquals(5, exhaustedFive.attempts());
        assertEquals(List.of(Duration.ofMillis(100), Duration.ofMillis(200),
                Duration.ofMillis(400), Duration.ofMillis(800)), sleeps);

        sleeps.clear();
        GatewayRetryRunner.AttemptResult<GatewayChargeOutcome> rejected =
                runner.execute(() -> GatewayChargeOutcome.rejected(422), GatewayChargeOutcome::isTransient);
        assertEquals(1, rejected.attempts());
        assertTrue(sleeps.isEmpty());

        GatewayRetryRunner interruptedRunner = new GatewayRetryRunner(
                new GatewayRetryPolicy(3, Duration.ofMillis(200)), d -> false);
        GatewayRetryRunner.AttemptResult<GatewayChargeOutcome> interrupted =
                interruptedRunner.execute(GatewayChargeOutcome::transientError, GatewayChargeOutcome::isTransient);
        assertEquals(1, interrupted.attempts());
        assertTrue(interrupted.outcome().isTransient());
    }

    @Test
    void formatsOutboxPayloadsWithProperEscaping() {
        Payment p = new Payment("pay-1", "inv-1", "acc-1", "k", Money.parse("120.50"), T0);
        assertEquals("{\"invoiceId\":\"inv-1\",\"accountId\":\"acc-1\",\"subscriptionId\":\"sub-1\","
                        + "\"paymentId\":\"pay-1\",\"amount\":\"120.50\",\"paidAt\":\"2027-03-10T12:00:00Z\"}",
                OutboxPayloads.invoicePaid("sub-1", p, T0));
        assertEquals("{\"paymentId\":\"pay-1\",\"invoiceId\":\"inv-1\","
                        + "\"reason\":\"DECLINED:a \\\"b\\\\c\\r\\t\\n\\u001f\\u0001\"}",
                OutboxPayloads.paymentFailed("pay-1", "inv-1", "DECLINED:a \"b\\c\r\t\n\u001f\u0001"));
        assertEquals("{\"paymentId\":\"pay-1\",\"refundId\":\"ref-1\",\"amount\":\"30.00\",\"refundedTotal\":\"60.00\"}",
                OutboxPayloads.paymentRefunded("pay-1", "ref-1", Money.parse("30.00"), Money.parse("60.00")));
    }
}

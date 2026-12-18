package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.domain.Money;
import java.time.Duration;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

class PaymentInputValidatorTest {

    @Test
    @DisplayName("AC-26: validates refund amount precision, bounds, and pathological exponents quickly")
    @Tag("risk-input-cost")
    @Tag("risk-money")
    @Tag("risk-storage")
    void validatesRefundAmountAndGatewayText() {
        assertEquals(Money.parse("0.01"), PaymentInputValidator.requireRefundAmount("0.01", "amount"));
        assertEquals(Money.parse("30.00"), PaymentInputValidator.requireRefundAmount(" 30 ", "amount"));
        assertEquals(Money.parse("30.00"), PaymentInputValidator.requireRefundAmount("30.000", "amount"));
        assertEquals(Money.parse("999999999999.99"),
                PaymentInputValidator.requireRefundAmount("999999999999.99", "amount"));

        assertInvalid(() -> PaymentInputValidator.requireRefundAmount(null, "amount"), "amount");
        assertInvalid(() -> PaymentInputValidator.requireRefundAmount("   ", "amount"), "amount");
        assertInvalid(() -> PaymentInputValidator.requireRefundAmount("0.00", "amount"), "amount");
        assertInvalid(() -> PaymentInputValidator.requireRefundAmount("-0.00", "amount"), "amount");
        assertInvalid(() -> PaymentInputValidator.requireRefundAmount("-1.00", "amount"), "amount");
        assertInvalid(() -> PaymentInputValidator.requireRefundAmount("30.001", "amount"), "amount");
        assertInvalid(() -> PaymentInputValidator.requireRefundAmount("abc", "amount"), "amount");
        assertInvalid(() -> PaymentInputValidator.requireRefundAmount("1000000000000.00", "amount"), "amount");
        assertInvalid(() -> PaymentInputValidator.requireRefundAmount("1".repeat(65), "amount"), "amount");

        long startNanos = System.nanoTime();
        assertInvalid(() -> PaymentInputValidator.requireRefundAmount("1E+20000000", "amount"), "amount");
        assertInvalid(() -> PaymentInputValidator.requireRefundAmount("1E-20000000", "amount"), "amount");
        assertTrue(Duration.ofNanos(System.nanoTime() - startNanos).toMillis() < 1000L);

        assertEquals("evt_1", PaymentInputValidator.requireGatewayText(" evt_1 ", "eventId"));
        assertEquals("x".repeat(200), PaymentInputValidator.requireGatewayText("x".repeat(200), "eventId"));
        assertInvalid(() -> PaymentInputValidator.requireGatewayText("x".repeat(201), "eventId"), "eventId");
        assertNull(PaymentInputValidator.optionalGatewayText(null, "declineCode"));
        assertNull(PaymentInputValidator.optionalGatewayText("   ", "declineCode"));
        assertEquals("card_declined", PaymentInputValidator.optionalGatewayText(" card_declined ", "declineCode"));
        assertInvalid(() -> PaymentInputValidator.optionalGatewayText("x".repeat(201), "declineCode"), "declineCode");
    }

    private static void assertInvalid(Runnable call, String field) {
        BillingException ex = assertThrows(BillingException.class, call::run);
        assertEquals(BillingException.Kind.INVALID, ex.kind());
        assertEquals("VALIDATION", ex.code());
        assertEquals(field, ex.detail());
    }
}

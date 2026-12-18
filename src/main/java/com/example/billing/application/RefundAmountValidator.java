package com.example.billing.application;

import com.example.billing.domain.Money;
import java.math.BigDecimal;

/**
 * Validates positive monetary refund amounts with pre-scaling precision bounds.
 */
public final class RefundAmountValidator {

    private static final int MAX_AMOUNT_LENGTH = 64;
    private static final long MAX_INTEGER_DIGITS = 12L;
    private static final int MAX_SCALE = 2;

    private RefundAmountValidator() {
    }

    public static Money requireRefundAmount(String raw, String field) {
        String trimmed = InputValidator.requireBounded(raw, MAX_AMOUNT_LENGTH, field);
        BigDecimal parsed = parseDecimal(trimmed, field);
        requirePositiveBoundedIntegerPart(parsed, field);
        BigDecimal stripped = parsed.stripTrailingZeros();
        if (stripped.scale() > MAX_SCALE) {
            throw BillingException.invalid(field);
        }
        return Money.ofDecimal(stripped);
    }

    private static BigDecimal parseDecimal(String trimmed, String field) {
        try {
            return new BigDecimal(trimmed);
        } catch (NumberFormatException ex) {
            throw BillingException.invalid(field, ex);
        }
    }

    private static void requirePositiveBoundedIntegerPart(BigDecimal parsed, String field) {
        long precision = parsed.precision();
        long integerDigits = precision - parsed.scale();
        if (parsed.signum() <= 0 || integerDigits > MAX_INTEGER_DIGITS) {
            throw BillingException.invalid(field);
        }
    }
}

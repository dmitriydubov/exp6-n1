package com.example.billing.application;

import com.example.billing.domain.Money;
import java.math.BigDecimal;

/**
 * Validates refund amounts and gateway text fields before database or parsing work.
 */
public final class PaymentInputValidator {

    private static final int MAX_AMOUNT_LENGTH = 64;
    private static final int MAX_INTEGER_DIGITS = 12;
    private static final int MAX_SCALE = 2;
    private static final int MAX_GATEWAY_TEXT_LENGTH = 200;

    public record IdempotentTarget(String parentId, String idempotencyKey) {
    }

    public record ValidatedRefund(String paymentId, String idempotencyKey, Money amount) {
    }

    private PaymentInputValidator() {
    }

    public static IdempotentTarget requireIdempotentTarget(
            String rawParentId, String parentField, String rawIdempotencyKey) {
        String parentId = InputValidator.requireKey(rawParentId, parentField);
        String key = InputValidator.requireKey(rawIdempotencyKey, "idempotencyKey");
        return new IdempotentTarget(parentId, key);
    }

    public static ValidatedRefund requireRefund(CreateRefundCommand cmd) {
        String paymentId = InputValidator.requireKey(cmd.paymentId(), "paymentId");
        String key = InputValidator.requireKey(cmd.idempotencyKey(), "idempotencyKey");
        Money amount = requireRefundAmount(cmd.amount(), "amount");
        return new ValidatedRefund(paymentId, key, amount);
    }

    public static Money requireRefundAmount(String raw, String field) {
        String trimmed = InputValidator.requireBounded(raw, MAX_AMOUNT_LENGTH, field);
        BigDecimal parsed = parseDecimal(trimmed, field);
        requirePositive(parsed, field);
        requireBoundedScale(parsed, field);
        return Money.ofDecimal(parsed);
    }

    public static String requireGatewayText(String raw, String field) {
        return InputValidator.requireBounded(raw, MAX_GATEWAY_TEXT_LENGTH, field);
    }

    public static String optionalGatewayText(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return InputValidator.requireBounded(raw, MAX_GATEWAY_TEXT_LENGTH, field);
    }

    private static BigDecimal parseDecimal(String text, String field) {
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException ex) {
            throw BillingException.invalid(field, ex);
        }
    }

    private static void requirePositive(BigDecimal parsed, String field) {
        if (parsed.signum() <= 0) {
            throw BillingException.invalid(field);
        }
    }

    private static void requireBoundedScale(BigDecimal parsed, String field) {
        long integerDigits = (long) parsed.precision() - parsed.scale();
        if (integerDigits > MAX_INTEGER_DIGITS || parsed.stripTrailingZeros().scale() > MAX_SCALE) {
            throw BillingException.invalid(field);
        }
    }
}

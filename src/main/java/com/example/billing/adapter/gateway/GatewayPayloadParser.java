package com.example.billing.adapter.gateway;

import com.example.billing.application.GatewayChargeOutcome;
import com.example.billing.application.GatewayRefundOutcome;
import java.util.Optional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Validates and decodes payment gateway JSON payloads into typed outcomes.
 */
final class GatewayPayloadParser {

    private static final int MAX_TEXT_LENGTH = 200;

    private final JsonMapper jsonMapper;

    GatewayPayloadParser(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    GatewayChargeOutcome parseCharge(byte[] body) {
        JsonNode root = readTree(body);
        if (root == null) {
            return GatewayChargeOutcome.transientFailure();
        }
        return decodeCharge(root);
    }

    GatewayRefundOutcome parseRefund(byte[] body) {
        JsonNode root = readTree(body);
        if (root == null) {
            return GatewayRefundOutcome.transientFailure();
        }
        return decodeRefund(root);
    }

    private JsonNode readTree(byte[] body) {
        try {
            return jsonMapper.readTree(body);
        } catch (JacksonException ex) {
            return null;
        }
    }

    private static GatewayChargeOutcome decodeCharge(JsonNode root) {
        Optional<IdAndStatus> pair = readIdAndStatus(root, "chargeId");
        if (pair.isEmpty()) {
            return GatewayChargeOutcome.transientFailure();
        }
        return decodeChargeStatus(root, pair.get().status(), pair.get().id());
    }

    private static GatewayChargeOutcome decodeChargeStatus(JsonNode root, String status, String chargeId) {
        if (!hasValidOptionalText(root, "declineCode")) {
            return GatewayChargeOutcome.transientFailure();
        }
        String declineCode = readOptionalText(root, "declineCode");
        return switch (status) {
            case "SUCCEEDED" -> GatewayChargeOutcome.succeeded(chargeId);
            case "PENDING" -> GatewayChargeOutcome.pending(chargeId);
            case "DECLINED" -> GatewayChargeOutcome.declined(chargeId, declineCode);
            default -> GatewayChargeOutcome.transientFailure();
        };
    }

    private static GatewayRefundOutcome decodeRefund(JsonNode root) {
        Optional<IdAndStatus> pair = readIdAndStatus(root, "refundId");
        if (pair.isEmpty()) {
            return GatewayRefundOutcome.transientFailure();
        }
        return toRefundOutcome(pair.get().status(), pair.get().id());
    }

    private static Optional<IdAndStatus> readIdAndStatus(JsonNode root, String idField) {
        Optional<String> id = readRequiredText(root, idField);
        Optional<String> status = readRequiredText(root, "status");
        if (id.isEmpty() || status.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new IdAndStatus(id.get(), status.get()));
    }

    private static GatewayRefundOutcome toRefundOutcome(String status, String refundId) {
        return switch (status) {
            case "SUCCEEDED" -> GatewayRefundOutcome.succeeded(refundId);
            case "FAILED" -> GatewayRefundOutcome.failed(refundId);
            default -> GatewayRefundOutcome.transientFailure();
        };
    }

    private static Optional<String> readRequiredText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (isAbsent(node) || !node.isString()) {
            return Optional.empty();
        }
        return boundedNonEmpty(node.asString().trim());
    }

    private static Optional<String> boundedNonEmpty(String value) {
        return isWithinBounds(value) ? Optional.of(value) : Optional.empty();
    }

    private static boolean isWithinBounds(String value) {
        return !value.isEmpty() && value.length() <= MAX_TEXT_LENGTH;
    }

    private static boolean hasValidOptionalText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (isAbsent(node)) {
            return true;
        }
        return node.isString() && node.asString().trim().length() <= MAX_TEXT_LENGTH;
    }

    private static String readOptionalText(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (isAbsent(node)) {
            return null;
        }
        String trimmed = node.asString().trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private static boolean isAbsent(JsonNode node) {
        return node == null || node.isNull();
    }

    private record IdAndStatus(String id, String status) {
    }
}

package com.example.billing.adapter.gateway;

import com.example.billing.application.GatewayChargeOutcome;
import com.example.billing.application.GatewayRefundOutcome;
import com.example.billing.application.GatewayRefundStatusOutcome;
import com.example.billing.application.GatewayStatusOutcome;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Classifies payment gateway HTTP status codes and JSON payloads into application outcomes.
 */
final class GatewayResponseClassifier {

    private static final int HTTP_OK = 200;
    private static final int HTTP_CREATED = 201;
    private static final int HTTP_BAD_REQUEST = 400;
    private static final int HTTP_NOT_FOUND = 404;
    private static final int HTTP_CONFLICT = 409;
    private static final int HTTP_UNPROCESSABLE = 422;
    private static final int MAX_ID_LENGTH = 200;

    private final JsonMapper jsonMapper;

    GatewayResponseClassifier(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    GatewayChargeOutcome classifyChargePost(int status, byte[] body) {
        return switch (status) {
            case HTTP_BAD_REQUEST, HTTP_CONFLICT, HTTP_UNPROCESSABLE -> GatewayChargeOutcome.rejected(status);
            case HTTP_CREATED -> readChargeBody(body);
            default -> GatewayChargeOutcome.transientError();
        };
    }

    GatewayStatusOutcome classifyChargeGet(int status, byte[] body) {
        return switch (status) {
            case HTTP_NOT_FOUND -> GatewayStatusOutcome.notFound();
            case HTTP_OK -> readChargeBody(body).toStatusOutcome();
            default -> GatewayStatusOutcome.transientError();
        };
    }

    GatewayRefundOutcome classifyRefundPost(int status, byte[] body) {
        return switch (status) {
            case HTTP_BAD_REQUEST, HTTP_CONFLICT, HTTP_UNPROCESSABLE -> GatewayRefundOutcome.rejected(status);
            case HTTP_CREATED -> readRefundBody(body);
            default -> GatewayRefundOutcome.transientError();
        };
    }

    GatewayRefundStatusOutcome classifyRefundGet(int status, byte[] body) {
        return switch (status) {
            case HTTP_NOT_FOUND -> GatewayRefundStatusOutcome.notFound();
            case HTTP_OK -> readRefundBody(body).toStatusOutcome();
            default -> GatewayRefundStatusOutcome.transientError();
        };
    }

    private GatewayChargeOutcome readChargeBody(byte[] body) {
        JsonNode root = readObject(body);
        String chargeId = readBoundedId(root, "chargeId");
        String decline = readDeclineOrSentinel(root);
        if (chargeId.isEmpty() || "\0".equals(decline)) {
            return GatewayChargeOutcome.transientError();
        }
        return mapChargeStatus(chargeId, readBoundedId(root, "status"), decline);
    }

    private static GatewayChargeOutcome mapChargeStatus(String chargeId, String status, String declineCode) {
        return switch (status) {
            case "SUCCEEDED" -> GatewayChargeOutcome.succeeded(chargeId);
            case "PENDING" -> GatewayChargeOutcome.pending(chargeId);
            case "DECLINED" -> GatewayChargeOutcome.declined(chargeId, declineCode);
            default -> GatewayChargeOutcome.transientError();
        };
    }

    private GatewayRefundOutcome readRefundBody(byte[] body) {
        JsonNode root = readObject(body);
        String refundId = readBoundedId(root, "refundId");
        if (refundId.isEmpty()) {
            return GatewayRefundOutcome.transientError();
        }
        return switch (readBoundedId(root, "status")) {
            case "SUCCEEDED" -> GatewayRefundOutcome.succeeded(refundId);
            case "FAILED" -> GatewayRefundOutcome.failed(refundId);
            default -> GatewayRefundOutcome.transientError();
        };
    }

    private JsonNode readObject(byte[] body) {
        try {
            JsonNode node = jsonMapper.readTree(body);
            return node.isObject() ? node : jsonMapper.createObjectNode();
        } catch (JacksonException ex) {
            return jsonMapper.createObjectNode();
        }
    }

    private static String readBoundedId(JsonNode root, String field) {
        JsonNode child = root.path(field);
        return child.isString() ? trimWithinLimit(child.stringValue()) : "";
    }

    private static String trimWithinLimit(String raw) {
        String trimmed = raw.trim();
        return trimmed.isEmpty() || trimmed.length() > MAX_ID_LENGTH ? "" : trimmed;
    }

    private static String readDeclineOrSentinel(JsonNode root) {
        JsonNode child = root.get("declineCode");
        if (child == null || child.isNull()) {
            return null;
        }
        return extractDeclineString(child);
    }

    private static String extractDeclineString(JsonNode child) {
        if (!child.isString() || child.stringValue().trim().length() > MAX_ID_LENGTH) {
            return "\0";
        }
        return child.stringValue().trim();
    }
}

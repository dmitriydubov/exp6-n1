package com.example.billing.adapter.web;

import com.example.billing.application.BillingException;
import com.example.billing.application.ScalarValidator;
import com.example.billing.application.WebhookCommand;
import com.example.billing.domain.WebhookEventType;
import java.time.Instant;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Parses and validates raw webhook JSON bytes after cryptographic signature verification.
 */
public class WebhookPayloadParser {

    private static final int MAX_FIELD_LENGTH = 200;
    private static final int MAX_TYPE_LENGTH = 64;

    private final JsonMapper jsonMapper;

    public WebhookPayloadParser(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    public WebhookCommand parse(byte[] rawBody) {
        JsonNode root = parseObject(rawBody);
        String eventId = requireBoundedField(root, "eventId", MAX_FIELD_LENGTH);
        String typeWire = requireBoundedField(root, "type", MAX_TYPE_LENGTH);
        WebhookEventType type = WebhookEventType.fromWire(typeWire)
                .orElseThrow(() -> BillingException.invalid("type"));
        String chargeId = requireBoundedField(root, "chargeId", MAX_FIELD_LENGTH);
        String merchantRef = requireBoundedField(root, "merchantReference", MAX_FIELD_LENGTH);
        Instant occurredAt = ScalarValidator.requireInstant(
                requireStringNode(root, "occurredAt"), "occurredAt");
        String declineCode = readOptionalDecline(root);
        return new WebhookCommand(eventId, type, chargeId, merchantRef, occurredAt, declineCode);
    }

    private JsonNode parseObject(byte[] rawBody) {
        try {
            JsonNode node = jsonMapper.readTree(rawBody);
            if (!node.isObject()) {
                throw BillingException.invalid("body");
            }
            return node;
        } catch (JacksonException ex) {
            throw BillingException.invalid("body", ex);
        }
    }

    private static String requireStringNode(JsonNode root, String field) {
        JsonNode child = root.get(field);
        if (child == null || !child.isString()) {
            throw BillingException.invalid(field);
        }
        return child.stringValue();
    }

    private static String requireBoundedField(JsonNode root, String field, int maxLength) {
        String trimmed = requireStringNode(root, field).trim();
        if (trimmed.isEmpty() || trimmed.length() > maxLength) {
            throw BillingException.invalid(field);
        }
        return trimmed;
    }

    private static String readOptionalDecline(JsonNode root) {
        JsonNode child = root.get("declineCode");
        if (child == null || child.isNull()) {
            return null;
        }
        return parsePresentDecline(child);
    }

    private static String parsePresentDecline(JsonNode child) {
        if (!child.isString()) {
            throw BillingException.invalid("declineCode");
        }
        return boundDeclineText(child.stringValue().trim());
    }

    private static String boundDeclineText(String trimmed) {
        if (trimmed.length() > MAX_FIELD_LENGTH) {
            throw BillingException.invalid("declineCode");
        }
        return trimmed.isEmpty() ? null : trimmed;
    }
}

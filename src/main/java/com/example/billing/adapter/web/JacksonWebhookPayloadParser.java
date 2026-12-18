package com.example.billing.adapter.web;

import com.example.billing.application.BillingException;
import com.example.billing.application.ParsedWebhookEvent;
import com.example.billing.application.PaymentInputValidator;
import com.example.billing.application.ScalarValidator;
import com.example.billing.application.WebhookEventType;
import com.example.billing.application.WebhookPayloadParser;
import java.time.Instant;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Parses and validates signed gateway webhook payloads in specification field order.
 */
public class JacksonWebhookPayloadParser implements WebhookPayloadParser {

    private final JsonMapper jsonMapper;

    public JacksonWebhookPayloadParser(JsonMapper jsonMapper) {
        this.jsonMapper = jsonMapper;
    }

    @Override
    public ParsedWebhookEvent parse(byte[] rawBody) {
        JsonNode root = readJsonObject(rawBody);
        String eventId = PaymentInputValidator.requireGatewayText(readRequiredString(root, "eventId"), "eventId");
        String rawType = readRequiredString(root, "type").trim();
        WebhookEventType type = parseEventType(rawType);
        String chargeId = PaymentInputValidator.requireGatewayText(readRequiredString(root, "chargeId"), "chargeId");
        String merchantRef = PaymentInputValidator.requireGatewayText(
                readRequiredString(root, "merchantReference"), "merchantReference");
        Instant occurredAt = ScalarValidator.requireInstant(readRequiredString(root, "occurredAt"), "occurredAt");
        String declineCode = readOptionalDeclineCode(root);
        return new ParsedWebhookEvent(eventId, type, rawType, chargeId, merchantRef, occurredAt, declineCode);
    }

    private JsonNode readJsonObject(byte[] rawBody) {
        JsonNode node = parseTree(rawBody);
        if (node == null || !node.isObject()) {
            throw BillingException.invalid("body");
        }
        return node;
    }

    private JsonNode parseTree(byte[] rawBody) {
        try {
            return jsonMapper.readTree(rawBody);
        } catch (JacksonException ex) {
            throw BillingException.invalid("body", ex);
        }
    }

    private static String readRequiredString(JsonNode root, String field) {
        JsonNode node = root.get(field);
        if (node == null || !node.isString()) {
            throw BillingException.invalid(field);
        }
        return node.asString();
    }

    private static String readOptionalDeclineCode(JsonNode root) {
        JsonNode node = root.get("declineCode");
        if (isAbsent(node)) {
            return null;
        }
        if (!node.isString()) {
            throw BillingException.invalid("declineCode");
        }
        return PaymentInputValidator.optionalGatewayText(node.asString(), "declineCode");
    }

    private static boolean isAbsent(JsonNode node) {
        return node == null || node.isNull();
    }

    private static WebhookEventType parseEventType(String rawType) {
        return switch (rawType) {
            case "charge.succeeded" -> WebhookEventType.CHARGE_SUCCEEDED;
            case "charge.declined" -> WebhookEventType.CHARGE_DECLINED;
            default -> throw BillingException.invalid("type");
        };
    }
}

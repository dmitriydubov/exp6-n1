package com.example.billing.adapter.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.example.billing.application.BillingException;
import com.example.billing.application.ParsedWebhookEvent;
import com.example.billing.application.WebhookEventType;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class JacksonWebhookPayloadParserTest {

    private final JacksonWebhookPayloadParser parser = new JacksonWebhookPayloadParser(JsonMapper.builder().build());

    @Test
    @DisplayName("AC-16: parses valid charge.succeeded and charge.declined events and ignores unknown fields")
    void parsesValidPayloads() {
        String ok = "{\"eventId\":\"evt_1\",\"type\":\"charge.succeeded\",\"chargeId\":\"ch_1\","
                + "\"merchantReference\":\"pay-1\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"extra\":123}";
        ParsedWebhookEvent parsed = parser.parse(ok.getBytes(StandardCharsets.UTF_8));
        assertEquals("evt_1", parsed.eventId());
        assertEquals(WebhookEventType.CHARGE_SUCCEEDED, parsed.type());
        assertEquals("charge.succeeded", parsed.rawType());
        assertEquals("ch_1", parsed.chargeId());
        assertEquals("pay-1", parsed.merchantReference());
        assertEquals(Instant.parse("2027-03-10T11:59:00Z"), parsed.occurredAt());
        assertNull(parsed.declineCode());

        String declined = "{\"eventId\":\"evt_2\",\"type\":\"charge.declined\",\"chargeId\":\"ch_2\","
                + "\"merchantReference\":\"pay-2\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":\"card_declined\"}";
        ParsedWebhookEvent dec = parser.parse(declined.getBytes(StandardCharsets.UTF_8));
        assertEquals(WebhookEventType.CHARGE_DECLINED, dec.type());
        assertEquals("card_declined", dec.declineCode());
    }

    @Test
    @DisplayName("AC-16: validates body structure, field order, types, lengths, and occurredAt")
    @Tag("risk-input-cost")
    @Tag("risk-storage")
    void rejectsMalformedOrInvalidFieldsInOrder() {
        assertInvalid("", "body");
        assertInvalid("not json", "body");
        assertInvalid("[]", "body");
        assertInvalid("{}", "eventId");
        assertInvalid("{\"eventId\":123}", "eventId");
        assertInvalid("{\"eventId\":\"   \",\"type\":\"charge.succeeded\"}", "eventId");
        assertInvalid("{\"eventId\":\"" + "e".repeat(201) + "\",\"type\":\"charge.succeeded\"}", "eventId");
        assertInvalid("{\"eventId\":\"e1\"}", "type");
        assertInvalid("{\"eventId\":\"e1\",\"type\":\"charge.refunded\"}", "type");
        assertInvalid("{\"eventId\":\"e1\",\"type\":\"charge.succeeded\"}", "chargeId");
        assertInvalid("{\"eventId\":\"e1\",\"type\":\"charge.succeeded\",\"chargeId\":\"c1\"}", "merchantReference");
        assertInvalid("{\"eventId\":\"e1\",\"type\":\"charge.succeeded\",\"chargeId\":\"c1\","
                + "\"merchantReference\":\"p1\"}", "occurredAt");
        assertInvalid("{\"eventId\":\"e1\",\"type\":\"charge.succeeded\",\"chargeId\":\"c1\","
                + "\"merchantReference\":\"p1\",\"occurredAt\":\"2027-03-10\"}", "occurredAt");
        assertInvalid("{\"eventId\":\"e1\",\"type\":\"charge.succeeded\",\"chargeId\":\"c1\","
                + "\"merchantReference\":\"p1\",\"occurredAt\":\"" + "9".repeat(10_000) + "\"}", "occurredAt");
        assertInvalid("{\"eventId\":\"e1\",\"type\":\"charge.succeeded\",\"chargeId\":\"c1\","
                + "\"merchantReference\":\"p1\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":123}", "declineCode");
        assertInvalid("{\"eventId\":\"e1\",\"type\":\"charge.succeeded\",\"chargeId\":\"c1\","
                + "\"merchantReference\":\"p1\",\"occurredAt\":\"2027-03-10T11:59:00Z\",\"declineCode\":\""
                + "d".repeat(201) + "\"}", "declineCode");
    }

    private void assertInvalid(String json, String expectedField) {
        BillingException ex = assertThrows(BillingException.class,
                () -> parser.parse(json.getBytes(StandardCharsets.UTF_8)));
        assertEquals(BillingException.Kind.INVALID, ex.kind());
        assertEquals("VALIDATION", ex.code());
        assertEquals(expectedField, ex.detail());
    }
}

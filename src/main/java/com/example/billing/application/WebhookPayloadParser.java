package com.example.billing.application;

public interface WebhookPayloadParser {

    ParsedWebhookEvent parse(byte[] rawBody);
}

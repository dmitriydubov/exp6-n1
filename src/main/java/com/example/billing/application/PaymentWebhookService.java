package com.example.billing.application;

/**
 * Verifies webhook signatures, parses raw payloads, and delegates transactional settlement.
 */
public class PaymentWebhookService {

    private final WebhookSignatureVerifier signatureVerifier;
    private final WebhookPayloadParser payloadParser;
    private final WebhookTransactionSteps txSteps;

    public PaymentWebhookService(
            WebhookSignatureVerifier signatureVerifier,
            WebhookPayloadParser payloadParser,
            WebhookTransactionSteps txSteps
    ) {
        this.signatureVerifier = signatureVerifier;
        this.payloadParser = payloadParser;
        this.txSteps = txSteps;
    }

    public WebhookResult handle(String signatureHeader, byte[] rawBody) {
        signatureVerifier.verify(signatureHeader, rawBody);
        ParsedWebhookEvent event = payloadParser.parse(rawBody);
        return txSteps.processVerified(event);
    }
}

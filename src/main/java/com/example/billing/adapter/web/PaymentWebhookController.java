package com.example.billing.adapter.web;

import com.example.billing.application.WebhookCommand;
import com.example.billing.application.WebhookSignatureVerifier;
import com.example.billing.application.WebhookTxWriter;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP webhook endpoint verifying HMAC-SHA256 signatures over raw request bytes before JSON parsing.
 */
@RestController
public class PaymentWebhookController {

    private final WebhookSignatureVerifier signatureVerifier;
    private final WebhookPayloadParser payloadParser;
    private final WebhookTxWriter webhookTxWriter;

    public PaymentWebhookController(
            WebhookSignatureVerifier signatureVerifier,
            WebhookPayloadParser payloadParser,
            WebhookTxWriter webhookTxWriter
    ) {
        this.signatureVerifier = signatureVerifier;
        this.payloadParser = payloadParser;
        this.webhookTxWriter = webhookTxWriter;
    }

    @PostMapping("/api/payment-gateway/webhooks")
    public WebhookOutcomeView handle(
            @RequestHeader(value = "Gateway-Signature", required = false) String signatureHeader,
            @RequestBody(required = false) byte[] rawBody
    ) {
        byte[] body = rawBody == null ? new byte[0] : rawBody;
        signatureVerifier.verify(signatureHeader, body);
        WebhookCommand command = payloadParser.parse(body);
        return PaymentViewMapper.toWebhookOutcomeView(webhookTxWriter.processEvent(command));
    }
}

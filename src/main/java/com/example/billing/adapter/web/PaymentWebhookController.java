package com.example.billing.adapter.web;

import com.example.billing.adapter.web.PaymentViews.WebhookAckView;
import com.example.billing.application.PaymentWebhookService;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * HTTP endpoint for signed payment gateway webhook notifications.
 */
@RestController
public class PaymentWebhookController {

    private final PaymentWebhookService webhooks;

    public PaymentWebhookController(PaymentWebhookService webhooks) {
        this.webhooks = webhooks;
    }

    @PostMapping("/api/payment-gateway/webhooks")
    public WebhookAckView receive(
            @RequestHeader(value = "Gateway-Signature", required = false) String signatureHeader,
            @RequestBody(required = false) byte[] rawBody
    ) {
        byte[] body = rawBody == null ? new byte[0] : rawBody;
        return PaymentViewMapper.toWebhookAckView(webhooks.handle(signatureHeader, body));
    }
}

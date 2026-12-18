package com.example.billing.domain;

import java.util.Optional;

public enum WebhookEventType {
    CHARGE_SUCCEEDED("charge.succeeded"),
    CHARGE_DECLINED("charge.declined");

    private final String wireValue;

    WebhookEventType(String wireValue) {
        this.wireValue = wireValue;
    }

    public String wireValue() {
        return wireValue;
    }

    public static Optional<WebhookEventType> fromWire(String raw) {
        for (WebhookEventType candidate : values()) {
            if (candidate.wireValue.equals(raw)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }
}

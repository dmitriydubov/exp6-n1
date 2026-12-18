package com.example.billing.application;

public record GatewayStatusOutcome(
        Kind kind,
        String chargeId,
        String declineCode
) {

    public enum Kind {
        SUCCEEDED,
        PENDING,
        DECLINED,
        NOT_FOUND,
        TRANSIENT_ERROR
    }

    public static GatewayStatusOutcome succeeded(String chargeId) {
        return new GatewayStatusOutcome(Kind.SUCCEEDED, chargeId, null);
    }

    public static GatewayStatusOutcome pending(String chargeId) {
        return new GatewayStatusOutcome(Kind.PENDING, chargeId, null);
    }

    public static GatewayStatusOutcome declined(String chargeId, String declineCode) {
        return new GatewayStatusOutcome(Kind.DECLINED, chargeId, declineCode);
    }

    public static GatewayStatusOutcome notFound() {
        return new GatewayStatusOutcome(Kind.NOT_FOUND, null, null);
    }

    public static GatewayStatusOutcome transientError() {
        return new GatewayStatusOutcome(Kind.TRANSIENT_ERROR, null, null);
    }

    public String failureReason() {
        if (kind == Kind.NOT_FOUND) {
            return "NOT_CHARGED";
        }
        return "DECLINED:" + (declineCode == null ? "" : declineCode);
    }
}

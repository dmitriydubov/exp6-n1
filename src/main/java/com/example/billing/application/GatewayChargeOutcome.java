package com.example.billing.application;

public record GatewayChargeOutcome(
        Kind kind,
        String chargeId,
        String declineCode,
        int httpStatus
) {

    public enum Kind {
        SUCCEEDED,
        PENDING,
        DECLINED,
        REJECTED,
        TRANSIENT_ERROR
    }

    public static GatewayChargeOutcome succeeded(String chargeId) {
        return new GatewayChargeOutcome(Kind.SUCCEEDED, chargeId, null, 0);
    }

    public static GatewayChargeOutcome pending(String chargeId) {
        return new GatewayChargeOutcome(Kind.PENDING, chargeId, null, 0);
    }

    public static GatewayChargeOutcome declined(String chargeId, String declineCode) {
        return new GatewayChargeOutcome(Kind.DECLINED, chargeId, declineCode, 0);
    }

    public static GatewayChargeOutcome rejected(int httpStatus) {
        return new GatewayChargeOutcome(Kind.REJECTED, null, null, httpStatus);
    }

    public static GatewayChargeOutcome transientError() {
        return new GatewayChargeOutcome(Kind.TRANSIENT_ERROR, null, null, 0);
    }

    public boolean isTransient() {
        return kind == Kind.TRANSIENT_ERROR;
    }

    public String failureReason() {
        if (kind == Kind.REJECTED) {
            return "GATEWAY_REJECTED:" + httpStatus;
        }
        return "DECLINED:" + (declineCode == null ? "" : declineCode);
    }

    public GatewayStatusOutcome toStatusOutcome() {
        return switch (kind) {
            case SUCCEEDED -> GatewayStatusOutcome.succeeded(chargeId);
            case PENDING -> GatewayStatusOutcome.pending(chargeId);
            case DECLINED -> GatewayStatusOutcome.declined(chargeId, declineCode);
            default -> GatewayStatusOutcome.transientError();
        };
    }
}

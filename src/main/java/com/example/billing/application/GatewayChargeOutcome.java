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
        NOT_FOUND,
        TRANSIENT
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

    public static GatewayChargeOutcome notFound() {
        return new GatewayChargeOutcome(Kind.NOT_FOUND, null, null, 0);
    }

    public static GatewayChargeOutcome transientFailure() {
        return new GatewayChargeOutcome(Kind.TRANSIENT, null, null, 0);
    }

    public boolean isTransient() {
        return kind == Kind.TRANSIENT;
    }
}

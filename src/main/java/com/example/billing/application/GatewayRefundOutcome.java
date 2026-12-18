package com.example.billing.application;

public record GatewayRefundOutcome(
        Kind kind,
        String refundId,
        int httpStatus
) {

    public enum Kind {
        SUCCEEDED,
        FAILED,
        REJECTED,
        NOT_FOUND,
        TRANSIENT
    }

    public static GatewayRefundOutcome succeeded(String refundId) {
        return new GatewayRefundOutcome(Kind.SUCCEEDED, refundId, 0);
    }

    public static GatewayRefundOutcome failed(String refundId) {
        return new GatewayRefundOutcome(Kind.FAILED, refundId, 0);
    }

    public static GatewayRefundOutcome rejected(int httpStatus) {
        return new GatewayRefundOutcome(Kind.REJECTED, null, httpStatus);
    }

    public static GatewayRefundOutcome notFound() {
        return new GatewayRefundOutcome(Kind.NOT_FOUND, null, 0);
    }

    public static GatewayRefundOutcome transientFailure() {
        return new GatewayRefundOutcome(Kind.TRANSIENT, null, 0);
    }

    public boolean isTransient() {
        return kind == Kind.TRANSIENT;
    }
}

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
        TRANSIENT_ERROR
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

    public static GatewayRefundOutcome transientError() {
        return new GatewayRefundOutcome(Kind.TRANSIENT_ERROR, null, 0);
    }

    public boolean isTransient() {
        return kind == Kind.TRANSIENT_ERROR;
    }

    public String failureReason() {
        if (kind == Kind.REJECTED) {
            return "GATEWAY_REJECTED:" + httpStatus;
        }
        return "FAILED";
    }

    public GatewayRefundStatusOutcome toStatusOutcome() {
        return switch (kind) {
            case SUCCEEDED -> GatewayRefundStatusOutcome.succeeded(refundId);
            case FAILED -> GatewayRefundStatusOutcome.failed(refundId);
            default -> GatewayRefundStatusOutcome.transientError();
        };
    }
}

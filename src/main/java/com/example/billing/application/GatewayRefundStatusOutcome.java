package com.example.billing.application;

public record GatewayRefundStatusOutcome(
        Kind kind,
        String refundId
) {

    public enum Kind {
        SUCCEEDED,
        FAILED,
        NOT_FOUND,
        TRANSIENT_ERROR
    }

    public static GatewayRefundStatusOutcome succeeded(String refundId) {
        return new GatewayRefundStatusOutcome(Kind.SUCCEEDED, refundId);
    }

    public static GatewayRefundStatusOutcome failed(String refundId) {
        return new GatewayRefundStatusOutcome(Kind.FAILED, refundId);
    }

    public static GatewayRefundStatusOutcome notFound() {
        return new GatewayRefundStatusOutcome(Kind.NOT_FOUND, null);
    }

    public static GatewayRefundStatusOutcome transientError() {
        return new GatewayRefundStatusOutcome(Kind.TRANSIENT_ERROR, null);
    }
}

package com.example.billing.application;

public record ReconcileResult(
        int checked,
        int succeeded,
        int failed,
        int stillPending
) {
}

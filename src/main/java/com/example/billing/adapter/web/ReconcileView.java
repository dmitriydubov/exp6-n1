package com.example.billing.adapter.web;

public record ReconcileView(
        int checked,
        int succeeded,
        int failed,
        int stillPending
) {
}

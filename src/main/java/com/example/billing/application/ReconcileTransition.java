package com.example.billing.application;

public enum ReconcileTransition {
    SUCCEEDED,
    FAILED,
    STILL_PENDING,
    ALREADY_CLOSED;

    public static ReconcileTransition fromApplied(boolean applied, ReconcileTransition target) {
        return applied ? target : ALREADY_CLOSED;
    }
}

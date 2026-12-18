package com.example.billing.application;

public record RetryAttemptResult<T>(T outcome, int attempts) {
}

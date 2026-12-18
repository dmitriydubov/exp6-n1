package com.example.billing.application;

import java.time.Duration;

public record GatewayRetryPolicy(
        int maxAttempts,
        Duration initialBackoff
) {
}

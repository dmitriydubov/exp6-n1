package com.example.billing.application;

import java.time.Duration;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Executes gateway calls with bounded attempts and exponential backoff on transient failures.
 */
public class GatewayRetryExecutor {

    private final int maxAttempts;
    private final Duration initialBackoff;
    private final BackoffSleeper sleeper;

    public GatewayRetryExecutor(int maxAttempts, Duration initialBackoff, BackoffSleeper sleeper) {
        this.maxAttempts = maxAttempts;
        this.initialBackoff = initialBackoff;
        this.sleeper = sleeper;
    }

    public <T> RetryAttemptResult<T> execute(Supplier<T> call, Predicate<T> retryable) {
        Duration delay = initialBackoff;
        T lastOutcome = null;
        int attempts = 0;
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            lastOutcome = call.get();
            attempts = attempt;
            if (!shouldWaitForRetry(lastOutcome, retryable, attempt, delay)) {
                break;
            }
            delay = delay.multipliedBy(2);
        }
        return new RetryAttemptResult<>(lastOutcome, attempts);
    }

    private <T> boolean shouldWaitForRetry(T outcome, Predicate<T> retryable, int attempt, Duration delay) {
        if (attempt == maxAttempts || !retryable.test(outcome)) {
            return false;
        }
        return sleeper.sleep(delay);
    }
}

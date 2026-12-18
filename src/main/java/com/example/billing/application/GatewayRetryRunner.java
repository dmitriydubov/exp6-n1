package com.example.billing.application;

import java.time.Duration;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Executes an external gateway call with exponential backoff on transient failures.
 */
public class GatewayRetryRunner {

    private final GatewayRetryPolicy policy;
    private final BackoffSleeper sleeper;

    public record AttemptResult<T>(T outcome, int attempts) {
    }

    public GatewayRetryRunner(GatewayRetryPolicy policy, BackoffSleeper sleeper) {
        this.policy = policy;
        this.sleeper = sleeper;
    }

    public <T> AttemptResult<T> execute(Supplier<T> call, Predicate<T> shouldRetry) {
        Duration backoff = policy.initialBackoff();
        int attempt = 1;
        T outcome = call.get();
        while (shouldContinue(attempt, outcome, shouldRetry)) {
            if (!sleeper.sleep(backoff)) {
                return new AttemptResult<>(outcome, attempt);
            }
            backoff = backoff.multipliedBy(2L);
            attempt++;
            outcome = call.get();
        }
        return new AttemptResult<>(outcome, attempt);
    }

    private <T> boolean shouldContinue(int attempt, T outcome, Predicate<T> shouldRetry) {
        return attempt < policy.maxAttempts() && shouldRetry.test(outcome);
    }
}

package com.example.billing.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.billing.adapter.gateway.ThreadBackoffSleeper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class GatewayRetryExecutorTest {

    @Test
    @DisplayName("AC-7, AC-8: applies exponential backoff up to maxAttempts and stops on terminal or interrupt")
    void appliesExponentialBackoffAndStopsOnFinalOutcome() {
        List<Duration> pauses = new ArrayList<>();
        GatewayRetryExecutor defaultRetry = new GatewayRetryExecutor(3, Duration.ofMillis(200), d -> {
            pauses.add(d);
            return true;
        });
        RetryAttemptResult<GatewayChargeOutcome> exhausted = defaultRetry.execute(
                GatewayChargeOutcome::transientFailure, GatewayChargeOutcome::isTransient);
        assertEquals(GatewayChargeOutcome.Kind.TRANSIENT, exhausted.outcome().kind());
        assertEquals(3, exhausted.attempts());
        assertEquals(List.of(Duration.ofMillis(200), Duration.ofMillis(400)), pauses);

        List<Duration> fivePauses = new ArrayList<>();
        GatewayRetryExecutor fiveRetry = new GatewayRetryExecutor(5, Duration.ofMillis(100), d -> {
            fivePauses.add(d);
            return true;
        });
        RetryAttemptResult<GatewayChargeOutcome> fiveExhausted = fiveRetry.execute(
                GatewayChargeOutcome::transientFailure, GatewayChargeOutcome::isTransient);
        assertEquals(5, fiveExhausted.attempts());
        assertEquals(List.of(Duration.ofMillis(100), Duration.ofMillis(200),
                Duration.ofMillis(400), Duration.ofMillis(800)), fivePauses);

        List<Duration> none = new ArrayList<>();
        GatewayRetryExecutor single = new GatewayRetryExecutor(1, Duration.ofMillis(200), d -> {
            none.add(d);
            return true;
        });
        assertEquals(1, single.execute(GatewayChargeOutcome::transientFailure, GatewayChargeOutcome::isTransient).attempts());
        assertTrue(none.isEmpty());

        AtomicInteger calls = new AtomicInteger();
        RetryAttemptResult<GatewayChargeOutcome> rejected = defaultRetry.execute(() -> {
            calls.incrementAndGet();
            return GatewayChargeOutcome.rejected(422);
        }, GatewayChargeOutcome::isTransient);
        assertEquals(1, calls.get());
        assertEquals(1, rejected.attempts());
        assertEquals(GatewayChargeOutcome.Kind.REJECTED, rejected.outcome().kind());
    }

    @Test
    @DisplayName("AC-8: stops retries when sleeper reports interruption and restores interrupt flag")
    void stopsOnInterruptedBackoff() {
        GatewayRetryExecutor interrupted = new GatewayRetryExecutor(3, Duration.ofMillis(50), d -> false);
        RetryAttemptResult<GatewayChargeOutcome> res = interrupted.execute(
                GatewayChargeOutcome::transientFailure, GatewayChargeOutcome::isTransient);
        assertEquals(1, res.attempts());
        assertEquals(GatewayChargeOutcome.Kind.TRANSIENT, res.outcome().kind());

        ThreadBackoffSleeper realSleeper = new ThreadBackoffSleeper();
        assertTrue(realSleeper.sleep(Duration.ofMillis(1)));
        Thread.currentThread().interrupt();
        assertFalse(realSleeper.sleep(Duration.ofSeconds(1)));
        assertTrue(Thread.interrupted());
    }
}

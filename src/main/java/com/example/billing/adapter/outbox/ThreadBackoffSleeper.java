package com.example.billing.adapter.outbox;

import com.example.billing.application.BackoffSleeper;
import java.time.Duration;

/**
 * Thread-sleeping backoff implementation that restores the thread interrupt status if interrupted.
 */
public class ThreadBackoffSleeper implements BackoffSleeper {

    @Override
    public boolean sleep(Duration duration) {
        try {
            Thread.sleep(duration);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}

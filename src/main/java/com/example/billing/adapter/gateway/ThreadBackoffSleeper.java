package com.example.billing.adapter.gateway;

import com.example.billing.application.BackoffSleeper;
import java.time.Duration;

/**
 * Sleeps on the calling thread between retry attempts, preserving interrupt status.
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

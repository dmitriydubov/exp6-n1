package com.example.billing.application;

import java.time.Duration;

@FunctionalInterface
public interface BackoffSleeper {

    boolean sleep(Duration duration);
}

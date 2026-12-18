package com.example.billing.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("billing.outbox")
public record OutboxProperties(
        Duration publishInterval
) {
}

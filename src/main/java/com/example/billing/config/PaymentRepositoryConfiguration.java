package com.example.billing.config;

import com.example.billing.adapter.persistence.JdbcGatewayEventRepository;
import com.example.billing.adapter.persistence.JdbcOutboxEventRepository;
import com.example.billing.adapter.persistence.JdbcPaymentRepository;
import com.example.billing.adapter.persistence.JdbcRefundRepository;
import com.example.billing.application.GatewayEventRepository;
import com.example.billing.application.OutboxEventRepository;
import com.example.billing.application.PaymentRepository;
import com.example.billing.application.RefundRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Wires JDBC persistence repositories for payments, refunds, outbox, and webhook events.
 */
@Configuration
public class PaymentRepositoryConfiguration {

    private final JdbcClient jdbc;

    public PaymentRepositoryConfiguration(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Bean
    public PaymentRepository paymentRepository() {
        return new JdbcPaymentRepository(jdbc);
    }

    @Bean
    public RefundRepository refundRepository() {
        return new JdbcRefundRepository(jdbc);
    }

    @Bean
    public OutboxEventRepository outboxEventRepository() {
        return new JdbcOutboxEventRepository(jdbc);
    }

    @Bean
    public GatewayEventRepository gatewayEventRepository() {
        return new JdbcGatewayEventRepository(jdbc);
    }
}

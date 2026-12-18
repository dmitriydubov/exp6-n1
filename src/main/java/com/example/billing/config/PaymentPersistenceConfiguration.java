package com.example.billing.config;

import com.example.billing.adapter.persistence.JdbcOutboxEventRepository;
import com.example.billing.adapter.persistence.JdbcPaymentGatewayEventRepository;
import com.example.billing.adapter.persistence.JdbcPaymentRepository;
import com.example.billing.adapter.persistence.JdbcRefundRepository;
import com.example.billing.application.OutboxEventRepository;
import com.example.billing.application.PaymentGatewayEventRepository;
import com.example.billing.application.PaymentRepository;
import com.example.billing.application.RefundRepository;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Wires JDBC repositories for payments, refunds, outbox events, and webhook events.
 */
@Configuration
public class PaymentPersistenceConfiguration {

    private final JdbcClient jdbc;

    public PaymentPersistenceConfiguration(JdbcClient jdbc) {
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
    public PaymentGatewayEventRepository paymentGatewayEventRepository() {
        return new JdbcPaymentGatewayEventRepository(jdbc);
    }
}

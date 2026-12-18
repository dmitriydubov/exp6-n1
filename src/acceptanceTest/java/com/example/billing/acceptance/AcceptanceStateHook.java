package com.example.billing.acceptance;

import io.cucumber.java.Before;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Truncates relational tables between scenarios so sequential runs remain isolated.
 */
public class AcceptanceStateHook {

    private final JdbcClient jdbc;

    public AcceptanceStateHook(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Before
    public void cleanDatabase() {
        jdbc.sql("DELETE FROM refunds").update();
        jdbc.sql("DELETE FROM payments").update();
        jdbc.sql("DELETE FROM outbox_events").update();
        jdbc.sql("DELETE FROM payment_gateway_events").update();
        jdbc.sql("DELETE FROM invoice_lines").update();
        jdbc.sql("DELETE FROM invoices").update();
        jdbc.sql("DELETE FROM usage_records").update();
        jdbc.sql("DELETE FROM subscriptions").update();
        jdbc.sql("DELETE FROM accounts").update();
        jdbc.sql("DELETE FROM plans").update();
        jdbc.sql("DELETE FROM audit_events").update();
    }
}

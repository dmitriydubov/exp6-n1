package com.example.billing.adapter.persistence;

import com.example.billing.application.PaymentRepository;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for invoice payments.
 */
public class JdbcPaymentRepository extends AbstractPendingJdbcRepository<Payment> implements PaymentRepository {

    private static final String COLUMNS =
            "id, invoice_id, account_id, idempotency_key, amount, refunded_amount, "
            + "status, charge_id, failure_reason, attempts, created_at, updated_at";
    private static final String SELECT_PAYMENTS = "SELECT " + COLUMNS + " FROM payments ";
    private static final PendingSql SQL = new PendingSql(
            SELECT_PAYMENTS + "WHERE id = :id",
            SELECT_PAYMENTS + "WHERE invoice_id = :parentId AND idempotency_key = :key",
            SELECT_PAYMENTS + "WHERE invoice_id = :parentId ORDER BY seq ASC",
            SELECT_PAYMENTS + "WHERE status = 'PENDING' AND created_at <= :cutoff ORDER BY seq ASC LIMIT :limit");

    public JdbcPaymentRepository(JdbcClient jdbc) {
        super(jdbc, "payments", COLUMNS, SQL);
    }

    @Override
    public Optional<Payment> findByIdForUpdate(String id) {
        return queryOne(SELECT_PAYMENTS + "WHERE id = :id FOR UPDATE", Map.of("id", id));
    }

    @Override
    public Optional<Payment> findPendingByInvoiceId(String invoiceId) {
        return queryOne(SELECT_PAYMENTS
                + "WHERE invoice_id = :invoiceId AND status = 'PENDING' ORDER BY seq ASC LIMIT 1",
                Map.of("invoiceId", invoiceId));
    }

    @Override
    public List<Payment> findByInvoiceId(String invoiceId) {
        return findByParent(invoiceId);
    }

    @Override
    public boolean insertIfAbsent(Payment payment) {
        Object[] row = {
                payment.id(), payment.invoiceId(), payment.accountId(), payment.idempotencyKey(),
                payment.amount().asBigDecimal(), payment.refundedAmount().asBigDecimal(),
                payment.status().name(), payment.chargeId(), payment.failureReason(), payment.attempts(),
                toUtc(payment.createdAt()), toUtc(payment.updatedAt())
        };
        return tryInsertValues(row);
    }

    @Override
    public boolean transitionFromPending(Payment payment) {
        return updateFromPending(
                "status = :status, charge_id = :chargeId, failure_reason = :failureReason, attempts = :attempts",
                payment.id(),
                payment.updatedAt(),
                JdbcRepositorySupport.params(
                        "status", payment.status().name(),
                        "chargeId", payment.chargeId(),
                        "failureReason", payment.failureReason(),
                        "attempts", payment.attempts()));
    }

    @Override
    public void updateRefundProgress(Payment payment) {
        String sql = "UPDATE payments SET refunded_amount = :refunded, status = :status, updated_at = :updatedAt WHERE id = :id";
        JdbcRepositorySupport.execute(jdbc, sql, Map.of(
                "refunded", payment.refundedAmount().asBigDecimal(), "status", payment.status().name(),
                "updatedAt", toUtc(payment.updatedAt()), "id", payment.id()));
    }

    @Override
    protected Payment mapRow(ResultSet rs) throws SQLException {
        return new Payment(rs.getString("id"), rs.getString("invoice_id"), rs.getString("account_id"),
                rs.getString("idempotency_key"), readMoney(rs, "amount"), readMoney(rs, "refunded_amount"),
                PaymentStatus.valueOf(rs.getString("status")), rs.getString("charge_id"),
                rs.getString("failure_reason"), rs.getInt("attempts"),
                readInstant(rs, "created_at"), readInstant(rs, "updated_at"));
    }
}

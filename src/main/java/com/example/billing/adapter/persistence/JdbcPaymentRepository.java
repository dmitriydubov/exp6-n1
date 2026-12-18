package com.example.billing.adapter.persistence;

import com.example.billing.application.PaymentRepository;
import com.example.billing.domain.Payment;
import com.example.billing.domain.PaymentStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for invoice payments and conditional status transitions.
 */
public class JdbcPaymentRepository extends AbstractSequencedJdbcRepository<Payment> implements PaymentRepository {

    private static final String COLUMNS =
            "id, invoice_id, account_id, idempotency_key, amount, refunded_amount, "
            + "status, charge_id, failure_reason, attempts, created_at, updated_at";
    private static final String SELECT_COLS = "SELECT " + COLUMNS + " FROM payments";
    private static final String SQL_BY_INVOICE =
            "SELECT " + COLUMNS + " FROM payments WHERE invoice_id = :parentId ORDER BY seq ASC";
    private static final String SQL_STUCK = "SELECT " + COLUMNS
            + " FROM payments WHERE status = 'PENDING' AND created_at <= :cutoff ORDER BY seq ASC LIMIT :limit";

    public JdbcPaymentRepository(JdbcClient jdbc) {
        super(jdbc, SELECT_COLS);
    }

    @Override
    public Optional<Payment> findByInvoiceAndKey(String invoiceId, String idempotencyKey) {
        return queryIdempotency("invoice_id", invoiceId, idempotencyKey);
    }

    @Override
    public Optional<Payment> findPendingByInvoiceId(String invoiceId) {
        String sql = SELECT_COLS + " WHERE invoice_id = :invoiceId AND status = 'PENDING' ORDER BY seq ASC LIMIT 1";
        return JdbcRepositorySupport.queryOptional(jdbc, sql, Map.of("invoiceId", invoiceId), this::mapRow);
    }

    @Override
    public List<Payment> findByInvoice(String invoiceId) {
        return queryByParent(SQL_BY_INVOICE, invoiceId);
    }

    @Override
    public List<Payment> findStuckPending(Instant cutoff, int limit) {
        return queryStuck(SQL_STUCK, cutoff, limit);
    }

    @Override
    public boolean insertIfAbsent(Payment p) {
        String sql = "INSERT INTO payments (" + COLUMNS + ") VALUES "
                + "(:id, :inv, :acc, :key, :amt, :refAmt, :st, :ch, :rsn, :att, :cr, :up)";
        try {
            Map<String, Object> vals = JdbcRepositorySupport.params(
                    "id", p.id(), "inv", p.invoiceId(), "acc", p.accountId(), "key", p.idempotencyKey(),
                    "amt", p.amount().asBigDecimal(), "refAmt", p.refundedAmount().asBigDecimal());
            vals.putAll(pendingTransitionParams(p));
            vals.put("cr", JdbcRepositorySupport.toUtc(p.createdAt()));
            JdbcRepositorySupport.execute(jdbc, sql, vals);
            return true;
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }

    @Override
    public boolean completeChargeFromPending(Payment updated) {
        String sql = "UPDATE payments SET status = :st, charge_id = :ch, failure_reason = :rsn, "
                + "attempts = :att, updated_at = :up WHERE id = :id AND status = 'PENDING'";
        return JdbcRepositorySupport.execute(jdbc, sql, pendingTransitionParams(updated)) == 1;
    }

    @Override
    public boolean resolveAsyncFromPending(Payment updated) {
        String sql = "UPDATE payments SET status = :st, charge_id = :ch, failure_reason = :rsn, "
                + "updated_at = :up WHERE id = :id AND status = 'PENDING'";
        return JdbcRepositorySupport.execute(jdbc, sql, pendingTransitionParams(updated)) == 1;
    }

    @Override
    public void updateRefunded(Payment updated) {
        String sql = "UPDATE payments SET refunded_amount = :refAmt, status = :st, updated_at = :up WHERE id = :id";
        JdbcRepositorySupport.execute(jdbc, sql, JdbcRepositorySupport.params(
                "refAmt", updated.refundedAmount().asBigDecimal(), "st", updated.status().name(),
                "up", JdbcRepositorySupport.toUtc(updated.updatedAt()), "id", updated.id()));
    }

    private static Map<String, Object> pendingTransitionParams(Payment p) {
        return JdbcRepositorySupport.params("id", p.id(), "st", p.status().name(), "ch", p.chargeId(),
                "rsn", p.failureReason(), "att", p.attempts(), "up", JdbcRepositorySupport.toUtc(p.updatedAt()));
    }

    @Override
    protected Payment mapRow(ResultSet rs) throws SQLException {
        var ts = JdbcRepositorySupport.readTimestamps(rs);
        return new Payment(rs.getString("id"), rs.getString("invoice_id"), rs.getString("account_id"),
                rs.getString("idempotency_key"), JdbcRepositorySupport.readMoney(rs, "amount"),
                JdbcRepositorySupport.readMoney(rs, "refunded_amount"),
                PaymentStatus.valueOf(rs.getString("status")), rs.getString("charge_id"),
                rs.getString("failure_reason"), rs.getInt("attempts"), ts.createdAt(), ts.updatedAt());
    }
}

package com.example.billing.adapter.persistence;

import com.example.billing.application.RefundRepository;
import com.example.billing.domain.Money;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for partial and full payment refunds.
 */
public class JdbcRefundRepository extends AbstractSequencedJdbcRepository<Refund> implements RefundRepository {

    private static final String COLUMNS = "id, payment_id, idempotency_key, amount, status, "
            + "gateway_refund_id, failure_reason, created_at, updated_at";
    private static final String SELECT_COLS = "SELECT " + COLUMNS + " FROM refunds";
    private static final String SQL_BY_PAYMENT =
            "SELECT " + COLUMNS + " FROM refunds WHERE payment_id = :parentId ORDER BY seq ASC";
    private static final String SQL_STUCK = "SELECT " + COLUMNS
            + " FROM refunds WHERE status = 'PENDING' AND created_at <= :cutoff ORDER BY seq ASC LIMIT :limit";

    public JdbcRefundRepository(JdbcClient jdbc) {
        super(jdbc, SELECT_COLS);
    }

    @Override
    public Optional<Refund> findByPaymentAndKey(String paymentId, String idempotencyKey) {
        return queryIdempotency("payment_id", paymentId, idempotencyKey);
    }

    @Override
    public List<Refund> findByPayment(String paymentId) {
        return queryByParent(SQL_BY_PAYMENT, paymentId);
    }

    @Override
    public List<Refund> findStuckPending(Instant cutoff, int limit) {
        return queryStuck(SQL_STUCK, cutoff, limit);
    }

    @Override
    public Money sumPendingAmountByPayment(String paymentId) {
        BigDecimal total = jdbc.sql("SELECT COALESCE(SUM(amount), 0) FROM refunds "
                        + "WHERE payment_id = :paymentId AND status = 'PENDING'")
                .param("paymentId", paymentId).query(BigDecimal.class).single();
        return Money.ofDecimal(total);
    }

    @Override
    public boolean insertIfAbsent(Refund r) {
        return JdbcRepositorySupport.tryInsertRow(jdbc, "refunds", COLUMNS,
                r.id(), r.paymentId(), r.idempotencyKey(), r.amount().asBigDecimal(),
                r.status().name(), r.gatewayRefundId(), r.failureReason(),
                JdbcRepositorySupport.toUtc(r.createdAt()), JdbcRepositorySupport.toUtc(r.updatedAt()));
    }

    @Override
    public boolean resolveFromPending(Refund updated) {
        String sql = "UPDATE refunds SET status = :status, gateway_refund_id = :gatewayId, "
                + "failure_reason = :reason, updated_at = :updatedAt WHERE id = :id AND status = 'PENDING'";
        return JdbcRepositorySupport.execute(jdbc, sql, JdbcRepositorySupport.params(
                "status", updated.status().name(), "gatewayId", updated.gatewayRefundId(),
                "reason", updated.failureReason(),
                "updatedAt", JdbcRepositorySupport.toUtc(updated.updatedAt()), "id", updated.id())) == 1;
    }

    @Override
    protected Refund mapRow(ResultSet rs) throws SQLException {
        var ts = JdbcRepositorySupport.readTimestamps(rs);
        return new Refund(rs.getString("id"), rs.getString("payment_id"), rs.getString("idempotency_key"),
                JdbcRepositorySupport.readMoney(rs, "amount"), RefundStatus.valueOf(rs.getString("status")),
                rs.getString("gateway_refund_id"), rs.getString("failure_reason"),
                ts.createdAt(), ts.updatedAt());
    }
}

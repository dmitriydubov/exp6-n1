package com.example.billing.adapter.persistence;

import com.example.billing.application.RefundRepository;
import com.example.billing.domain.Money;
import com.example.billing.domain.Refund;
import com.example.billing.domain.RefundStatus;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for payment refunds.
 */
public class JdbcRefundRepository extends AbstractPendingJdbcRepository<Refund> implements RefundRepository {

    private static final String COLUMNS =
            "id, payment_id, idempotency_key, amount, status, gateway_refund_id, failure_reason, created_at, updated_at";
    private static final String SELECT_REFUNDS = "SELECT " + COLUMNS + " FROM refunds ";
    private static final PendingSql SQL = new PendingSql(
            SELECT_REFUNDS + "WHERE id = :id",
            SELECT_REFUNDS + "WHERE payment_id = :parentId AND idempotency_key = :key",
            SELECT_REFUNDS + "WHERE payment_id = :parentId ORDER BY seq ASC",
            SELECT_REFUNDS + "WHERE status = 'PENDING' AND created_at <= :cutoff ORDER BY seq ASC LIMIT :limit");

    public JdbcRefundRepository(JdbcClient jdbc) {
        super(jdbc, "refunds", COLUMNS, SQL);
    }

    @Override
    public List<Refund> findByPaymentId(String paymentId) {
        return findByParent(paymentId);
    }

    @Override
    public Money sumPendingAmountByPaymentId(String paymentId) {
        BigDecimal total = jdbc.sql("SELECT COALESCE(SUM(amount), 0) FROM refunds "
                        + "WHERE payment_id = :paymentId AND status = 'PENDING'")
                .param("paymentId", paymentId)
                .query(BigDecimal.class)
                .single();
        return Money.ofDecimal(total);
    }

    @Override
    public boolean insertIfAbsent(Refund refund) {
        return tryInsertValues(
                refund.id(), refund.paymentId(), refund.idempotencyKey(), refund.amount().asBigDecimal(),
                refund.status().name(), refund.gatewayRefundId(), refund.failureReason(),
                toUtc(refund.createdAt()), toUtc(refund.updatedAt()));
    }

    @Override
    public boolean transitionFromPending(Refund refund) {
        return updateFromPending(
                "status = :status, gateway_refund_id = :gatewayRefundId, failure_reason = :failureReason",
                refund.id(),
                refund.updatedAt(),
                JdbcRepositorySupport.params(
                        "status", refund.status().name(),
                        "gatewayRefundId", refund.gatewayRefundId(),
                        "failureReason", refund.failureReason()));
    }

    @Override
    protected Refund mapRow(ResultSet rs) throws SQLException {
        return new Refund(rs.getString("id"), rs.getString("payment_id"), rs.getString("idempotency_key"),
                readMoney(rs, "amount"), RefundStatus.valueOf(rs.getString("status")),
                rs.getString("gateway_refund_id"), rs.getString("failure_reason"),
                readInstant(rs, "created_at"), readInstant(rs, "updated_at"));
    }
}

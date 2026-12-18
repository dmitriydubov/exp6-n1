package com.example.billing.adapter.persistence;

import com.example.billing.domain.Money;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Base JDBC repository for idempotent entities reconciled while PENDING.
 */
abstract class AbstractPendingJdbcRepository<T> {

    protected final JdbcClient jdbc;
    private final String table;
    private final String columns;
    private final PendingSql sql;

    protected AbstractPendingJdbcRepository(JdbcClient jdbc, String table, String columns, PendingSql sql) {
        this.jdbc = jdbc;
        this.table = table;
        this.columns = columns;
        this.sql = sql;
    }

    public Optional<T> findById(String id) {
        return JdbcRepositorySupport.queryOptional(jdbc, sql.byId(), Map.of("id", id), this::mapRow);
    }

    public Optional<T> findByIdempotencyKey(String parentId, String idempotencyKey) {
        return JdbcRepositorySupport.queryOptional(jdbc, sql.byIdempotencyKey(),
                JdbcRepositorySupport.params("parentId", parentId, "key", idempotencyKey), this::mapRow);
    }

    public List<T> findStuckPending(Instant cutoff, int limit) {
        return JdbcRepositorySupport.queryList(jdbc, sql.stuckPending(),
                JdbcRepositorySupport.params("cutoff", JdbcRepositorySupport.toUtc(cutoff), "limit", limit), this::mapRow);
    }

    protected Optional<T> queryOne(String fullSql, Map<String, Object> params) {
        return JdbcRepositorySupport.queryOptional(jdbc, fullSql, params, this::mapRow);
    }

    protected List<T> findByParent(String parentId) {
        return JdbcRepositorySupport.queryList(jdbc, sql.byParent(), Map.of("parentId", parentId), this::mapRow);
    }

    protected boolean tryInsertValues(Object... values) {
        return JdbcRepositorySupport.tryInsertRow(jdbc, table, columns, values);
    }

    protected boolean updateFromPending(String setClause, String id, Instant updatedAt, Map<String, Object> fields) {
        Map<String, Object> all = new LinkedHashMap<>(fields);
        all.put("updatedAt", JdbcRepositorySupport.toUtc(updatedAt));
        all.put("id", id);
        String updateSql = "UPDATE " + table + " SET " + setClause
                + ", updated_at = :updatedAt WHERE id = :id AND status = 'PENDING'";
        return JdbcRepositorySupport.execute(jdbc, updateSql, all) == 1;
    }

    protected static OffsetDateTime toUtc(Instant instant) {
        return JdbcRepositorySupport.toUtc(instant);
    }

    protected static Money readMoney(ResultSet rs, String column) throws SQLException {
        return Money.ofDecimal(rs.getBigDecimal(column));
    }

    protected static Instant readInstant(ResultSet rs, String column) throws SQLException {
        return JdbcRepositorySupport.readInstant(rs, column);
    }

    protected abstract T mapRow(ResultSet rs) throws SQLException;

    record PendingSql(String byId, String byIdempotencyKey, String byParent, String stuckPending) {
    }
}

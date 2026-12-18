package com.example.billing.adapter.persistence;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Shared single-row, row-locking, and sequence-ordered query base for JDBC payment and refund adapters.
 */
abstract class AbstractSequencedJdbcRepository<T> {

    protected final JdbcClient jdbc;
    private final String selectCols;

    protected AbstractSequencedJdbcRepository(JdbcClient jdbc, String selectCols) {
        this.jdbc = jdbc;
        this.selectCols = selectCols;
    }

    protected abstract T mapRow(ResultSet rs) throws SQLException;

    public final Optional<T> findById(String id) {
        return JdbcRepositorySupport.queryOptional(jdbc, selectCols + " WHERE id = :id", Map.of("id", id), this::mapRow);
    }

    public final Optional<T> findByIdForUpdate(String id) {
        return JdbcRepositorySupport.queryOptional(
                jdbc, selectCols + " WHERE id = :id FOR UPDATE", Map.of("id", id), this::mapRow);
    }

    protected final Optional<T> queryIdempotency(String parentColumn, String parentId, String idempotencyKey) {
        String sql = selectCols + " WHERE " + parentColumn + " = :parentId AND idempotency_key = :key";
        return JdbcRepositorySupport.queryOptional(
                jdbc, sql, JdbcRepositorySupport.params("parentId", parentId, "key", idempotencyKey), this::mapRow);
    }

    protected final List<T> queryByParent(String sql, String parentId) {
        return JdbcRepositorySupport.queryList(jdbc, sql, Map.of("parentId", parentId), this::mapRow);
    }

    protected final List<T> queryStuck(String sql, Instant cutoff, int limit) {
        return JdbcRepositorySupport.queryList(
                jdbc, sql, JdbcRepositorySupport.params("cutoff", JdbcRepositorySupport.toUtc(cutoff), "limit", limit),
                this::mapRow);
    }
}

package com.example.billing.adapter.persistence;

import com.example.billing.domain.Money;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Shared parameter-binding, row insertion, duplicate-key handling, and UTC timestamp helpers for JDBC repositories.
 */
final class JdbcRepositorySupport {

    @FunctionalInterface
    interface RowReader<T> {
        T read(ResultSet rs) throws SQLException;
    }

    record RowTimestamps(Instant createdAt, Instant updatedAt) {
    }

    private JdbcRepositorySupport() {
    }

    static Map<String, Object> params(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            map.put((String) keyValues[i], keyValues[i + 1]);
        }
        return map;
    }

    static int execute(JdbcClient jdbc, String sql, Map<String, Object> values) {
        return jdbc.sql(sql).params(values).update();
    }

    static void insertRow(JdbcClient jdbc, String table, String columnsCsv, Object... values) {
        String placeholders = Arrays.stream(values).map(v -> "?").collect(Collectors.joining(", "));
        String sql = "INSERT INTO " + table + " (" + columnsCsv + ") VALUES (" + placeholders + ")";
        jdbc.sql(sql).params(Arrays.asList(values)).update();
    }

    static boolean tryInsertRow(JdbcClient jdbc, String table, String columnsCsv, Object... values) {
        try {
            insertRow(jdbc, table, columnsCsv, values);
            return true;
        } catch (DuplicateKeyException ex) {
            return false;
        }
    }

    static <T> Optional<T> queryOptional(JdbcClient jdbc, String sql, Map<String, Object> values, RowReader<T> reader) {
        return jdbc.sql(sql).params(values).query((rs, rowNum) -> reader.read(rs)).optional();
    }

    static <T> List<T> queryList(JdbcClient jdbc, String sql, Map<String, Object> values, RowReader<T> reader) {
        return jdbc.sql(sql).params(values).query((rs, rowNum) -> reader.read(rs)).list();
    }

    static OffsetDateTime toUtc(Instant instant) {
        return instant == null ? null : OffsetDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    static Instant readInstant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime raw = rs.getObject(column, OffsetDateTime.class);
        return raw == null ? null : raw.toInstant();
    }

    static Money readMoney(ResultSet rs, String column) throws SQLException {
        return Money.ofDecimal(rs.getBigDecimal(column));
    }

    static RowTimestamps readTimestamps(ResultSet rs) throws SQLException {
        return new RowTimestamps(readInstant(rs, "created_at"), readInstant(rs, "updated_at"));
    }
}

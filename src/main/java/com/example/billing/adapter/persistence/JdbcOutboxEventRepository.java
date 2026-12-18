package com.example.billing.adapter.persistence;

import com.example.billing.application.OutboxEventRepository;
import com.example.billing.domain.OutboxEvent;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for transactional outbox events.
 */
public class JdbcOutboxEventRepository implements OutboxEventRepository {

    private static final String SELECT_UNPUBLISHED =
            "SELECT id, seq, aggregate_type, aggregate_id, event_type, payload, created_at, published_at "
            + "FROM outbox_events WHERE published_at IS NULL ORDER BY seq ASC LIMIT :limit";

    private final JdbcClient jdbc;

    public JdbcOutboxEventRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(OutboxEvent e) {
        String sql = "INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload, "
                + "created_at, published_at) VALUES (:id, :aggType, :aggId, :evType, :payload, :cr, :pub)";
        JdbcRepositorySupport.execute(jdbc, sql, JdbcRepositorySupport.params(
                "id", e.id(), "aggType", e.aggregateType(), "aggId", e.aggregateId(),
                "evType", e.eventType(), "payload", e.payload(),
                "cr", JdbcRepositorySupport.toUtc(e.createdAt()), "pub", JdbcRepositorySupport.toUtc(e.publishedAt())));
    }

    @Override
    public List<OutboxEvent> findUnpublished(int limit) {
        return JdbcRepositorySupport.queryList(jdbc, SELECT_UNPUBLISHED, Map.of("limit", limit),
                JdbcOutboxEventRepository::mapRow);
    }

    @Override
    public boolean markPublished(String id, Instant publishedAt) {
        String sql = "UPDATE outbox_events SET published_at = :publishedAt WHERE id = :id AND published_at IS NULL";
        return JdbcRepositorySupport.execute(jdbc, sql,
                JdbcRepositorySupport.params("publishedAt", JdbcRepositorySupport.toUtc(publishedAt), "id", id)) == 1;
    }

    private static OutboxEvent mapRow(ResultSet rs) throws SQLException {
        return new OutboxEvent(rs.getString("id"), rs.getLong("seq"), rs.getString("aggregate_type"),
                rs.getString("aggregate_id"), rs.getString("event_type"), rs.getString("payload"),
                JdbcRepositorySupport.readInstant(rs, "created_at"),
                JdbcRepositorySupport.readInstant(rs, "published_at"));
    }
}

package com.example.billing.adapter.persistence;

import com.example.billing.application.OutboxEventRepository;
import com.example.billing.domain.OutboxEvent;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Relational persistence adapter for transactional outbox events.
 */
public class JdbcOutboxEventRepository implements OutboxEventRepository {

    private static final String SELECT_UNPUBLISHED =
            "SELECT id, seq, aggregate_type, aggregate_id, event_type, payload, created_at, published_at "
            + "FROM outbox_events WHERE published_at IS NULL ORDER BY seq ASC LIMIT :limit";
    private static final String INSERT_SQL =
            "INSERT INTO outbox_events (id, aggregate_type, aggregate_id, event_type, payload, created_at, published_at) "
            + "VALUES (:id, :aggType, :aggId, :evType, :payload, :createdAt, :publishedAt)";

    private final JdbcClient jdbc;

    public JdbcOutboxEventRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(OutboxEvent event) {
        JdbcRepositorySupport.execute(jdbc, INSERT_SQL, JdbcRepositorySupport.params(
                "id", event.id(), "aggType", event.aggregateType(), "aggId", event.aggregateId(),
                "evType", event.eventType(), "payload", event.payload(),
                "createdAt", JdbcRepositorySupport.toUtc(event.createdAt()),
                "publishedAt", JdbcRepositorySupport.toUtc(event.publishedAt())));
    }

    @Override
    public List<OutboxEvent> findUnpublished(int limit) {
        return jdbc.sql(SELECT_UNPUBLISHED)
                .param("limit", limit)
                .query((rs, rowNum) -> readEvent(rs))
                .list();
    }

    @Override
    public boolean markPublished(String id, Instant publishedAt) {
        int rows = jdbc.sql("UPDATE outbox_events SET published_at = :publishedAt WHERE id = :id AND published_at IS NULL")
                .param("publishedAt", JdbcRepositorySupport.toUtc(publishedAt))
                .param("id", id)
                .update();
        return rows == 1;
    }

    private static OutboxEvent readEvent(ResultSet rs) throws SQLException {
        return new OutboxEvent(
                rs.getString("id"), rs.getLong("seq"), rs.getString("aggregate_type"),
                rs.getString("aggregate_id"), rs.getString("event_type"), rs.getString("payload"),
                JdbcRepositorySupport.readInstant(rs, "created_at"),
                JdbcRepositorySupport.readInstant(rs, "published_at"));
    }
}

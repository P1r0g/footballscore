package edu.rutmiit.demo.demorest.event;

import edu.rutmiit.demo.events.EventMetadata;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class OutboxStore {
    private final JdbcTemplate jdbc;

    public OutboxStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void append(Long matchId,
                       EventMetadata metadata,
                       String routingKey,
                       String payload) {
        var occurredAt = metadata.timestamp().atOffset(ZoneOffset.UTC);

        jdbc.update("""
            INSERT INTO outbox_events
                (id, match_id, event_type, routing_key,
                 payload, occurred_at, next_attempt_at)
            VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?, ?)
            """,
                UUID.fromString(metadata.eventId()),
                matchId,
                metadata.eventType(),
                routingKey,
                payload,
                occurredAt,
                occurredAt);
    }

    public List<UUID> due() {
        return jdbc.query("""
                SELECT id FROM outbox_events
                WHERE published_at IS NULL AND next_attempt_at <= clock_timestamp()
                ORDER BY next_attempt_at, occurred_at, id LIMIT 50
                """, (rs, n) -> rs.getObject("id", UUID.class));
    }

    // Однократный атомарный захват с запасом времени для сетевого подтверждения.
    public Optional<PendingEvent> reserve(UUID id) {
        return jdbc.query("""
                UPDATE outbox_events
                SET attempt_count = attempt_count + 1,
                    next_attempt_at = clock_timestamp() + interval '5 seconds'
                        + LEAST(30, power(2, LEAST(attempt_count, 5))) * interval '1 second'
                WHERE id = ? AND published_at IS NULL AND next_attempt_at <= clock_timestamp()
                RETURNING id, routing_key, payload
                """, (rs, n) -> new PendingEvent(rs.getObject("id", UUID.class),
                rs.getString("routing_key"), rs.getString("payload")), id).stream().findFirst();
    }

    public void markPublished(UUID id) {
        jdbc.update("""
                UPDATE outbox_events SET published_at = clock_timestamp()
                WHERE id = ? AND published_at IS NULL
                """, id);
    }

    public record PendingEvent(UUID id, String routingKey, String payload) {}
}

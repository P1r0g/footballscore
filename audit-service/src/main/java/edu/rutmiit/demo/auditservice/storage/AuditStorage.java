package edu.rutmiit.demo.auditservice.storage;

import edu.rutmiit.demo.auditservice.model.AuditEntry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public class AuditStorage {
    private final JdbcTemplate jdbc;

    public AuditStorage(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Optional<AuditEntry> saveOnce(AuditEntry entry) {
        UUID eventId = UUID.fromString(entry.eventId());
        int claimed = jdbc.update("""
                INSERT INTO processed_messages(event_id)
                VALUES (?) ON CONFLICT (event_id) DO NOTHING
                """, eventId);
        if (claimed == 0) {
            return Optional.empty();
        }

        Long sequence = jdbc.queryForObject("""
                INSERT INTO audit_entries
                    (event_id, event_type, source, event_timestamp, received_at, description)
                VALUES (?, ?, ?, ?, ?, ?) RETURNING sequence_number
                """, Long.class, eventId, entry.eventType(), entry.source(),
                entry.eventTimestamp().atOffset(ZoneOffset.UTC),
                entry.receivedAt().atOffset(ZoneOffset.UTC), entry.description());
        return Optional.of(new AuditEntry(sequence, entry.eventId(), entry.eventType(), entry.source(),
                entry.eventTimestamp(), entry.receivedAt(), entry.description()));
    }

    public List<AuditEntry> findLatest(int limit) {
        if (limit < 0) {
            throw new IllegalArgumentException("limit must be non-negative");
        }
        return jdbc.query("""
                SELECT * FROM audit_entries ORDER BY sequence_number DESC LIMIT ?
                """, (rs, n) -> new AuditEntry(
                rs.getLong("sequence_number"),
                rs.getString("event_id"),
                rs.getString("event_type"),
                rs.getString("source"),
                rs.getObject("event_timestamp", OffsetDateTime.class).toInstant(),
                rs.getObject("received_at", OffsetDateTime.class).toInstant(),
                rs.getString("description")), limit);
    }

    public int count() {
        return jdbc.queryForObject("SELECT count(*) FROM audit_entries", Integer.class);
    }
}

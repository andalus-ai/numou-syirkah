package tech.kayys.numou.syirkah.persistence.jdbc;

import tech.kayys.numou.syirkah.application.outbox.OutboxDispatchPort;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** PostgreSQL outbox adapter. Claiming is tenant-scoped and safe across competing workers. */
public final class JdbcOutboxDispatchPort implements OutboxDispatchPort {
    private final DataSource dataSource;

    public JdbcOutboxDispatchPort(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    @Override
    public List<ClaimedEvent> claim(ClaimRequest request) {
        String sql = """
                WITH candidates AS (
                    SELECT event_id
                    FROM syirkah_outbox current_event
                    WHERE tenant_id = ? AND company_id = ?
                      AND (
                        (delivery_state = 'PENDING' AND next_attempt_at <= clock_timestamp())
                        OR (delivery_state = 'IN_FLIGHT' AND lease_until <= clock_timestamp())
                      )
                      AND NOT EXISTS (
                        SELECT 1 FROM syirkah_outbox earlier
                        WHERE earlier.tenant_id = current_event.tenant_id
                          AND earlier.company_id = current_event.company_id
                          AND earlier.aggregate_type = current_event.aggregate_type
                          AND earlier.aggregate_id = current_event.aggregate_id
                          AND earlier.aggregate_sequence < current_event.aggregate_sequence
                          AND earlier.delivery_state <> 'PUBLISHED'
                      )
                    ORDER BY occurred_at, event_id
                    FOR UPDATE SKIP LOCKED
                    LIMIT ?
                )
                UPDATE syirkah_outbox event
                SET delivery_state = 'IN_FLIGHT',
                    claimed_by = ?,
                    lease_token = gen_random_uuid(),
                    lease_until = clock_timestamp() + (? * interval '1 millisecond'),
                    attempts = attempts + 1,
                    attempts_in_cycle = attempts_in_cycle + 1
                FROM candidates
                WHERE event.event_id = candidates.event_id
                RETURNING event.event_id, event.tenant_id, event.company_id, event.aggregate_type,
                          event.aggregate_id, event.aggregate_sequence, event.event_type,
                          event.schema_version, event.payload::text, event.occurred_at,
                          event.attempts_in_cycle, event.lease_token::text
                """;
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection, request.tenantId(), request.companyId());
            List<ClaimedEvent> events = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, request.tenantId());
                statement.setString(2, request.companyId());
                statement.setInt(3, request.batchSize());
                statement.setString(4, request.workerId());
                statement.setLong(5, request.leaseDuration().toMillis());
                try (ResultSet rows = statement.executeQuery()) {
                    while (rows.next()) events.add(new ClaimedEvent(
                            rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4),
                            rows.getString(5), rows.getLong(6), rows.getString(7), rows.getInt(8),
                            rows.getString(9), rows.getTimestamp(10).toInstant(), rows.getInt(11), rows.getString(12)));
                }
            }
            connection.commit();
            return List.copyOf(events);
        } catch (SQLException failure) {
            throw persistence("Unable to claim Syirkah outbox events", failure);
        }
    }

    @Override
    public boolean markPublished(String tenantId, String companyId, String eventId,
                                 String leaseToken, Instant publishedAt) {
        return updateLease(tenantId, companyId, eventId, leaseToken, """
                UPDATE syirkah_outbox
                SET delivery_state = 'PUBLISHED', published_at = ?, delivered_at = ?,
                    claimed_by = NULL, lease_token = NULL, lease_until = NULL, last_error = NULL
                WHERE tenant_id = ? AND company_id = ? AND event_id = ?
                  AND delivery_state = 'IN_FLIGHT' AND lease_token = ?
                  AND lease_until > clock_timestamp()
                """, publishedAt, publishedAt);
    }

    @Override
    public FailureDisposition markFailed(String tenantId, String companyId, String eventId,
                                          String leaseToken, String error, Instant retryAt, int maxAttempts) {
        if (maxAttempts < 1) throw new IllegalArgumentException("maxAttempts must be positive");
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection, tenantId, companyId);
            String sql = """
                    UPDATE syirkah_outbox
                    SET delivery_state = CASE WHEN attempts_in_cycle >= ? THEN 'DEAD' ELSE 'PENDING' END,
                        next_attempt_at = ?, last_error = ?,
                        dead_lettered_at = CASE WHEN attempts_in_cycle >= ? THEN clock_timestamp() ELSE NULL END,
                        claimed_by = NULL, lease_token = NULL, lease_until = NULL
                    WHERE tenant_id = ? AND company_id = ? AND event_id = ?
                      AND delivery_state = 'IN_FLIGHT' AND lease_token = ? AND lease_until > clock_timestamp()
                    RETURNING delivery_state
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setInt(1, maxAttempts);
                statement.setTimestamp(2, Timestamp.from(retryAt));
                statement.setString(3, error);
                statement.setInt(4, maxAttempts);
                statement.setString(5, tenantId);
                statement.setString(6, companyId);
                statement.setString(7, eventId);
                statement.setObject(8, UUID.fromString(leaseToken));
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) {
                        connection.commit();
                        return FailureDisposition.LEASE_LOST;
                    }
                    var state = rows.getString(1);
                    connection.commit();
                    return "DEAD".equals(state) ? FailureDisposition.DEAD_LETTERED : FailureDisposition.RETRY_SCHEDULED;
                }
            }
        } catch (SQLException failure) {
            throw persistence("Unable to record Syirkah outbox failure", failure);
        }
    }


    @Override
    public boolean replayDeadLetter(String tenantId, String companyId, String eventId,
                                    String actorRef, String reason, Instant requestedAt) {
        if (actorRef == null || actorRef.isBlank()) throw new IllegalArgumentException("actorRef must not be blank");
        if (reason == null || reason.isBlank() || reason.length() > 2000)
            throw new IllegalArgumentException("reason must contain 1..2000 characters");
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection, tenantId, companyId);
            String previousError;
            try (PreparedStatement select = connection.prepareStatement("""
                    SELECT last_error FROM syirkah_outbox
                    WHERE tenant_id = ? AND company_id = ? AND event_id = ?
                      AND delivery_state = 'DEAD'
                    FOR UPDATE
                    """)) {
                select.setString(1, tenantId);
                select.setString(2, companyId);
                select.setString(3, eventId);
                try (ResultSet rows = select.executeQuery()) {
                    if (!rows.next()) {
                        connection.commit();
                        return false;
                    }
                    previousError = rows.getString(1);
                }
            }
            try (PreparedStatement update = connection.prepareStatement("""
                    UPDATE syirkah_outbox
                    SET delivery_state = 'PENDING', attempts_in_cycle = 0,
                        next_attempt_at = ?, dead_lettered_at = NULL, last_error = NULL,
                        claimed_by = NULL, lease_token = NULL, lease_until = NULL
                    WHERE tenant_id = ? AND company_id = ? AND event_id = ?
                      AND delivery_state = 'DEAD'
                    """)) {
                update.setTimestamp(1, Timestamp.from(requestedAt));
                update.setString(2, tenantId);
                update.setString(3, companyId);
                update.setString(4, eventId);
                if (update.executeUpdate() != 1) throw new SQLException("dead-letter state changed while locked");
            }
            try (PreparedStatement audit = connection.prepareStatement("""
                    INSERT INTO syirkah_outbox_replay
                    (tenant_id, company_id, event_id, replayed_by, reason, previous_error, replayed_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """)) {
                audit.setString(1, tenantId);
                audit.setString(2, companyId);
                audit.setString(3, eventId);
                audit.setString(4, actorRef);
                audit.setString(5, reason);
                audit.setString(6, previousError);
                audit.setTimestamp(7, Timestamp.from(requestedAt));
                audit.executeUpdate();
            }
            connection.commit();
            return true;
        } catch (SQLException failure) {
            throw persistence("Unable to replay Syirkah dead-letter event", failure);
        }
    }

    private boolean updateLease(String tenantId, String companyId, String eventId, String leaseToken,
                                String sql, Instant publishedAt, Instant deliveredAt) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection, tenantId, companyId);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setTimestamp(1, Timestamp.from(publishedAt));
                statement.setTimestamp(2, Timestamp.from(deliveredAt));
                statement.setString(3, tenantId);
                statement.setString(4, companyId);
                statement.setString(5, eventId);
                statement.setObject(6, UUID.fromString(leaseToken));
                boolean updated = statement.executeUpdate() == 1;
                connection.commit();
                return updated;
            }
        } catch (SQLException failure) {
            throw persistence("Unable to acknowledge Syirkah outbox event", failure);
        }
    }

    private static void setScope(Connection connection, String tenantId, String companyId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT set_config('app.tenant_id', ?, true), set_config('app.company_id', ?, true)")) {
            statement.setString(1, tenantId);
            statement.setString(2, companyId);
            statement.execute();
        }
    }

    private static PersistenceException persistence(String message, SQLException failure) {
        return new PersistenceException(message, failure);
    }

    public static final class PersistenceException extends RuntimeException {
        public PersistenceException(String message, Throwable cause) { super(message, cause); }
    }
}

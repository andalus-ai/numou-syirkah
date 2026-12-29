package tech.kayys.numou.syirkah.persistence.jdbc;

import tech.kayys.numou.syirkah.application.ledger.PartnerEconomicLedgerStore;
import tech.kayys.numou.syirkah.domain.ledger.PartnerEconomicMovement;
import tech.kayys.numou.syirkah.domain.ledger.PartnerEconomicLedger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * PostgreSQL append adapter. A single transaction owns sequence allocation,
 * movement rows, command idempotency and the integration outbox event.
 */
public final class JdbcPartnerEconomicLedgerStore implements PartnerEconomicLedgerStore {
    private final DataSource dataSource;

    public JdbcPartnerEconomicLedgerStore(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    @Override
    public AppendReceipt append(AppendCommand command) {
        Objects.requireNonNull(command, "command");
        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            try {
                connection.setAutoCommit(false);
                AppendReceipt receipt = appendWithinTransaction(connection, command);
                connection.commit();
                return receipt;
            } catch (RuntimeException | SQLException | Error failure) {
                rollback(connection, failure);
                if (failure instanceof RuntimeException runtime) throw runtime;
                if (failure instanceof Error error) throw error;
                throw new PersistenceException("Unable to append Syirkah economic ledger command", failure);
            } finally {
                try { connection.setAutoCommit(previousAutoCommit); }
                catch (SQLException ignored) { /* connection close returns it to the pool */ }
            }
        } catch (SQLException failure) {
            throw new PersistenceException("Unable to acquire or close Syirkah database connection", failure);
        }
    }

    /**
     * Checks command idempotency within a caller-owned transaction. This is
     * used before approval revalidation so a retry of an already committed
     * materialization remains replayable even if its approval is later revoked.
     */
    AppendReceipt findExistingWithinTransaction(Connection connection, AppendCommand command) throws SQLException {
        setScope(connection, command.tenantId(), command.companyId());
        lock(connection, "agreement", command.tenantId(), command.companyId(), command.agreementId());
        lock(connection, "idempotency", command.tenantId(), command.companyId(), command.idempotencyKey());
        return findIdempotency(connection, command);
    }

    /**
     * Appends using the caller's transaction. The caller owns commit/rollback;
     * this method never changes auto-commit or closes the connection.
     */
    AppendReceipt appendWithinTransaction(Connection connection, AppendCommand command) throws SQLException {
        setScope(connection, command.tenantId(), command.companyId());
        lock(connection, "agreement", command.tenantId(), command.companyId(), command.agreementId());
        lock(connection, "idempotency", command.tenantId(), command.companyId(), command.idempotencyKey());

        AppendReceipt existing = findIdempotency(connection, command);
        if (existing != null) return existing;

        validateAgainstPersistedLedger(connection, command);
        allocateSequence(connection, command);
        insertMovements(connection, command);
        insertOutbox(connection, command);
        AppendReceipt receipt = new AppendReceipt(command.eventId(),
                command.expectedLastSequence() + 1, command.resultingLastSequence(), AppendStatus.APPENDED);
        insertIdempotency(connection, command, receipt);
        return receipt;
    }

    private static AppendReceipt findIdempotency(Connection connection, AppendCommand command) throws SQLException {
        String sql = """
                SELECT request_fingerprint, event_id, first_sequence, last_sequence
                FROM syirkah_economic_command
                WHERE tenant_id = ? AND company_id = ? AND idempotency_key = ?
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, command.tenantId());
            statement.setString(2, command.companyId());
            statement.setString(3, command.idempotencyKey());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                if (!command.requestFingerprint().equals(rows.getString(1))) {
                    throw new IdempotencyConflictException("idempotency key was already used with a different request fingerprint");
                }
                return new AppendReceipt(rows.getString(2), rows.getLong(3), rows.getLong(4), AppendStatus.ALREADY_APPENDED);
            }
        }
    }


    private static void validateAgainstPersistedLedger(Connection connection, AppendCommand command) throws SQLException {
        String sql = """
                SELECT movement_id, tenant_id, company_id, agreement_id, agreement_revision, party_id,
                       movement_type, reversal_of_movement_id, amount, currency_code, currency_scale,
                       source_reference, source_content_hash, evidence_reference, aggregate_sequence, occurred_at
                FROM syirkah_economic_movement
                WHERE tenant_id = ? AND company_id = ? AND agreement_id = ?
                ORDER BY aggregate_sequence
                """;
        List<PartnerEconomicMovement> history = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, command.tenantId());
            statement.setString(2, command.companyId());
            statement.setString(3, command.agreementId());
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    history.add(new PartnerEconomicMovement(
                            rows.getString(1), rows.getString(2), rows.getString(3), rows.getString(4),
                            rows.getInt(5), rows.getString(6), PartnerEconomicMovement.MovementType.valueOf(rows.getString(7)),
                            rows.getString(8), rows.getBigDecimal(9), rows.getString(10), rows.getInt(11),
                            rows.getString(12), rows.getString(13), rows.getString(14), rows.getLong(15),
                            rows.getTimestamp(16).toInstant()));
                }
            }
        }
        PartnerEconomicLedger ledger = new PartnerEconomicLedger(command.tenantId(), command.companyId(),
                command.agreementId(), command.currencyCode(), command.currencyScale(), history);
        if (ledger.lastSequence() != command.expectedLastSequence()) {
            throw new OptimisticConcurrencyException("agreement sequence changed; expected " + command.expectedLastSequence()
                    + " but persisted history ends at " + ledger.lastSequence());
        }
        for (PartnerEconomicMovement movement : command.movements()) ledger.append(movement);
        // Force projection invariants to be evaluated before any durable write.
        var parties = command.movements().stream().map(PartnerEconomicMovement::partyId).distinct().toList();
        for (String partyId : parties) {
            ledger.capitalBalance(partyId);
            ledger.profitEntitlement(partyId);
            ledger.distributionLiability(partyId);
        }
    }

    private static void allocateSequence(Connection connection, AppendCommand command) throws SQLException {
        String sql = """
                INSERT INTO syirkah_economic_ledger_sequence
                    (tenant_id, company_id, agreement_id, last_sequence)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (tenant_id, company_id, agreement_id)
                DO UPDATE SET last_sequence = EXCLUDED.last_sequence
                WHERE syirkah_economic_ledger_sequence.last_sequence = ?
                RETURNING last_sequence
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, command.tenantId());
            statement.setString(2, command.companyId());
            statement.setString(3, command.agreementId());
            statement.setLong(4, command.resultingLastSequence());
            statement.setLong(5, command.expectedLastSequence());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) throw new OptimisticConcurrencyException(
                        "agreement sequence changed; expected " + command.expectedLastSequence());
            }
        }
    }

    private static void insertMovements(Connection connection, AppendCommand command) throws SQLException {
        String sql = """
                INSERT INTO syirkah_economic_movement
                (movement_id, tenant_id, company_id, agreement_id, agreement_revision, party_id,
                 movement_type, reversal_of_movement_id, amount, currency_code, currency_scale,
                 source_reference, source_content_hash, evidence_reference, aggregate_sequence, occurred_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (PartnerEconomicMovement movement : command.movements()) {
                statement.setString(1, movement.movementId());
                statement.setString(2, movement.tenantId());
                statement.setString(3, movement.companyId());
                statement.setString(4, movement.agreementId());
                statement.setInt(5, movement.agreementRevision());
                statement.setString(6, movement.partyId());
                statement.setString(7, movement.type().name());
                statement.setString(8, movement.reversalOfMovementId());
                statement.setBigDecimal(9, movement.amount());
                statement.setString(10, movement.currencyCode());
                statement.setInt(11, movement.currencyScale());
                statement.setString(12, movement.sourceReference());
                statement.setString(13, movement.sourceContentHash());
                statement.setString(14, movement.evidenceReference());
                statement.setLong(15, movement.aggregateSequence());
                statement.setTimestamp(16, Timestamp.from(movement.occurredAt()));
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private static void insertOutbox(Connection connection, AppendCommand command) throws SQLException {
        String payload = payload(command);
        String sql = """
                INSERT INTO syirkah_outbox
                (event_id, tenant_id, company_id, aggregate_type, aggregate_id,
                 aggregate_sequence, event_type, schema_version, payload, occurred_at)
                VALUES (?, ?, ?, 'SYIRKAH_PARTNER_LEDGER', ?, ?, 'PartnerEconomicMovementsAppended', 1, CAST(? AS jsonb), ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, command.eventId());
            statement.setString(2, command.tenantId());
            statement.setString(3, command.companyId());
            statement.setString(4, command.agreementId());
            statement.setLong(5, command.resultingLastSequence());
            statement.setString(6, payload);
            statement.setTimestamp(7, Timestamp.from(command.occurredAt()));
            statement.executeUpdate();
        }
    }

    private static void insertIdempotency(Connection connection, AppendCommand command, AppendReceipt receipt)
            throws SQLException {
        String sql = """
                INSERT INTO syirkah_economic_command
                (tenant_id, company_id, idempotency_key, request_fingerprint, event_id, first_sequence, last_sequence, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, command.tenantId());
            statement.setString(2, command.companyId());
            statement.setString(3, command.idempotencyKey());
            statement.setString(4, command.requestFingerprint());
            statement.setString(5, receipt.eventId());
            statement.setLong(6, receipt.firstSequence());
            statement.setLong(7, receipt.lastSequence());
            statement.setTimestamp(8, Timestamp.from(command.occurredAt()));
            statement.executeUpdate();
        }
    }

    private static String payload(AppendCommand command) {
        StringBuilder json = new StringBuilder("{");
        json.append(field("tenantId", command.tenantId())).append(',')
                .append(field("companyId", command.companyId())).append(',')
                .append(field("agreementId", command.agreementId())).append(',')
                .append("\"firstSequence\":").append(command.expectedLastSequence() + 1).append(',')
                .append("\"lastSequence\":").append(command.resultingLastSequence()).append(',')
                .append("\"movementIds\":[");
        for (int i = 0; i < command.movements().size(); i++) {
            if (i > 0) json.append(',');
            json.append('"').append(escape(command.movements().get(i).movementId())).append('"');
        }
        json.append(']');
        if (command.correlationId() != null) json.append(',').append(field("correlationId", command.correlationId()));
        if (command.causationId() != null) json.append(',').append(field("causationId", command.causationId()));
        return json.append('}').toString();
    }

    private static String field(String key, String value) {
        return "\"" + escape(key) + "\":\"" + escape(value) + "\"";
    }

    private static String escape(String value) {
        StringBuilder result = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> result.append("\\\"");
                case '\\' -> result.append("\\\\");
                case '\n' -> result.append("\\n");
                case '\r' -> result.append("\\r");
                case '\t' -> result.append("\\t");
                default -> {
                    if (c < 0x20) result.append(String.format("\\u%04x", (int) c));
                    else result.append(c);
                }
            }
        }
        return result.toString();
    }

    private static void lock(Connection connection, String kind, String tenant, String company, String key)
            throws SQLException {
        String lockKey = kind + "|" + tenant.length() + ":" + tenant + "|" + company.length() + ":" + company
                + "|" + key.length() + ":" + key;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
            statement.setString(1, lockKey);
            statement.execute();
        }
    }

    private static void setScope(Connection connection, String tenant, String company) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT set_config('app.tenant_id', ?, true), set_config('app.company_id', ?, true)")) {
            statement.setString(1, tenant);
            statement.setString(2, company);
            statement.execute();
        }
    }

    private static void rollback(Connection connection, Throwable failure) {
        try { connection.rollback(); }
        catch (SQLException rollbackFailure) { failure.addSuppressed(rollbackFailure); }
    }

    public static class PersistenceException extends RuntimeException {
        public PersistenceException(String message, Throwable cause) { super(message, cause); }
    }
    public static final class IdempotencyConflictException extends PersistenceException {
        public IdempotencyConflictException(String message) { super(message, null); }
    }
    public static final class OptimisticConcurrencyException extends PersistenceException {
        public OptimisticConcurrencyException(String message) { super(message, null); }
    }
}

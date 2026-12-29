package tech.kayys.numou.syirkah.persistence.jdbc;

import tech.kayys.numou.syirkah.application.calculation.ApplyCalculationSnapshotService.*;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

/**
 * PostgreSQL transaction adapter for the Syirkah calculation application.
 * All Work operations use one JDBC connection and one commit/rollback boundary.
 */
public final class JdbcTransactionPort implements TransactionPort {
    private final DataSource dataSource;
    private final Clock clock;
    private final TransactionalEvidenceReader evidenceReader;

    public JdbcTransactionPort(DataSource dataSource, Clock clock, TransactionalEvidenceReader evidenceReader) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.evidenceReader = Objects.requireNonNull(evidenceReader, "evidenceReader");
    }

    @Override
    public <T> T inTransaction(Function<Work, T> callback) {
        Objects.requireNonNull(callback, "callback");
        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            int previousIsolation = connection.getTransactionIsolation();
            connection.setAutoCommit(false);
            connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            try {
                T result = callback.apply(new JdbcWork(connection));
                connection.commit();
                return result;
            } catch (RuntimeException | Error failure) {
                rollback(connection, failure);
                throw failure;
            } catch (SQLException failure) {
                rollback(connection, failure);
                throw new PersistenceException("Syirkah transaction failed", failure);
            } finally {
                try {
                    connection.setTransactionIsolation(previousIsolation);
                    connection.setAutoCommit(previousAutoCommit);
                } catch (SQLException ignored) {
                    // Closing returns the connection to the pool; do not mask the outcome.
                }
            }
        } catch (SQLException failure) {
            throw new PersistenceException("Unable to acquire or close Syirkah database connection", failure);
        }
    }

    private final class JdbcWork implements Work {
        private final Connection connection;
        private String tenantId;
        private String companyId;

        private JdbcWork(Connection connection) {
            this.connection = connection;
        }

        @Override
        public void setTenantScope(String tenant, String company) {
            scope(tenant, company);
        }

        @Override
        public AgreementState findAgreementForUpdate(String agreementId) {
            requireScope();
            try {
                return evidenceReader.findAgreementForUpdate(connection, tenantId, companyId, agreementId);
            } catch (SQLException failure) {
                throw persistence("Unable to lock and read Syirkah agreement revision", failure);
            }
        }

        @Override
        public ApprovalEvidence findApprovalForUpdate(String approvalId) {
            requireScope();
            try {
                return evidenceReader.findApprovalForUpdate(connection, tenantId, companyId, approvalId);
            } catch (SQLException failure) {
                throw persistence("Unable to lock and read Syirkah approval evidence", failure);
            }
        }

        @Override
        public void setTenantScope(String tenant, String company) {
            scope(tenant, company);
        }

        @Override
        public AgreementState findAgreementForUpdate(String agreementId) {
            if (tenantId == null) throw new IllegalStateException("tenant scope must be set before agreement lookup");
            try {
                return Objects.requireNonNull(
                        agreements.findForUpdate(connection, tenantId, companyId, agreementId),
                        "agreement reader result");
            } catch (SQLException failure) {
                throw persistence("Unable to lock/read Syirkah agreement revision", failure);
            }
        }

        @Override
        public ApprovalEvidence findApprovalForUpdate(String approvalId) {
            if (tenantId == null) throw new IllegalStateException("tenant scope must be set before approval lookup");
            try {
                return Objects.requireNonNull(
                        approvals.findForUpdate(connection, tenantId, companyId, approvalId),
                        "approval reader result");
            } catch (SQLException failure) {
                throw persistence("Unable to lock/read Syirkah approval evidence", failure);
            }
        }

        @Override
        public IdempotencyRecord findIdempotency(String tenant, String company, String key) {
            scope(tenant, company);
            String sql = """
                    SELECT request_fingerprint, application_id, aggregate_sequence
                    FROM syirkah_idempotency
                    WHERE tenant_id = ? AND company_id = ? AND idempotency_key = ?
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, tenant);
                statement.setString(2, company);
                statement.setString(3, key);
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) return null;
                    return new IdempotencyRecord(tenant, company, key, rows.getString(1),
                            rows.getString(2), rows.getLong(3));
                }
            } catch (SQLException failure) {
                throw persistence("Unable to read Syirkah idempotency record", failure);
            }
        }

        @Override
        public long appendPartnerMovements(String applicationId, CalculationSnapshot snapshot,
                                           String actorRef, Instant occurredAt) {
            scope(snapshot.tenantId(), snapshot.companyId());
            long sequence = nextSequence(snapshot.tenantId(), snapshot.companyId(), snapshot.agreementId());
            String sql = """
                    INSERT INTO syirkah_partner_movement
                    (movement_id, tenant_id, company_id, application_id, agreement_id,
                     agreement_revision, party_id, amount, currency_code, currency_scale,
                     allocation_basis, allocation_ratio, calculation_hash, occurred_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (var allocation : snapshot.allocations()) {
                    statement.setString(1, UUID.randomUUID().toString());
                    statement.setString(2, snapshot.tenantId());
                    statement.setString(3, snapshot.companyId());
                    statement.setString(4, applicationId);
                    statement.setString(5, snapshot.agreementId());
                    statement.setInt(6, snapshot.agreementRevision());
                    statement.setString(7, allocation.partyId());
                    statement.setBigDecimal(8, allocation.amount());
                    statement.setString(9, snapshot.currencyCode());
                    statement.setInt(10, snapshot.currencyScale());
                    statement.setString(11, allocation.allocationBasis());
                    statement.setString(12, allocation.allocationRatio());
                    statement.setString(13, snapshot.contentHash());
                    statement.setTimestamp(14, Timestamp.from(occurredAt));
                    statement.addBatch();
                }
                if (!snapshot.allocations().isEmpty()) statement.executeBatch();
                return sequence;
            } catch (SQLException failure) {
                throw persistence("Unable to append Syirkah partner movements", failure);
            }
        }

        @Override
        public void recordApplication(ApplicationRecord record) {
            scope(record.tenantId(), record.companyId());
            String sql = """
                    INSERT INTO syirkah_application
                    (application_id, tenant_id, company_id, calculation_id, agreement_id,
                     agreement_revision, calculation_hash, policy_id, policy_version,
                     approval_id, applied_by, applied_at, aggregate_sequence)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, record.applicationId());
                statement.setString(2, record.tenantId());
                statement.setString(3, record.companyId());
                statement.setString(4, record.calculationId());
                statement.setString(5, record.agreementId());
                statement.setInt(6, record.agreementRevision());
                statement.setString(7, record.calculationHash());
                statement.setString(8, record.policyId());
                statement.setString(9, record.policyVersion());
                statement.setString(10, record.approvalId());
                statement.setString(11, record.appliedBy());
                statement.setTimestamp(12, Timestamp.from(record.appliedAt()));
                statement.setLong(13, record.aggregateSequence());
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw persistence("Unable to persist Syirkah application record", failure);
            }
        }

        @Override
        public void storeIdempotency(IdempotencyRecord record) {
            scope(record.tenantId(), record.companyId());
            String sql = """
                    INSERT INTO syirkah_idempotency
                    (tenant_id, company_id, idempotency_key, request_fingerprint,
                     application_id, aggregate_sequence, created_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, record.tenantId());
                statement.setString(2, record.companyId());
                statement.setString(3, record.key());
                statement.setString(4, record.requestFingerprint());
                statement.setString(5, record.applicationId());
                statement.setLong(6, record.aggregateSequence());
                statement.setTimestamp(7, Timestamp.from(clock.instant()));
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw persistence("Unable to persist Syirkah idempotency record", failure);
            }
        }

        @Override
        public void enqueue(CalculationAppliedEvent event) {
            scope(event.tenantId(), event.companyId());
            String sql = """
                    INSERT INTO syirkah_outbox
                    (event_id, tenant_id, company_id, aggregate_type, aggregate_id,
                     aggregate_sequence, event_type, schema_version, payload, occurred_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
                    """;
            String payload = "{"
                    + json("applicationId", event.applicationId()) + ","
                    + json("tenantId", event.tenantId()) + ","
                    + json("companyId", event.companyId()) + ","
                    + json("calculationId", event.calculationId()) + ","
                    + json("agreementId", event.agreementId()) + ","
                    + "\"agreementRevision\":" + event.agreementRevision() + ","
                    + json("calculationHash", event.calculationHash()) + ","
                    + json("policyId", event.policyId()) + ","
                    + json("policyVersion", event.policyVersion()) + ","
                    + "\"aggregateSequence\":" + event.aggregateSequence() + ","
                    + nullableJson("correlationId", event.correlationId()) + ","
                    + nullableJson("causationId", event.causationId())
                    + "}";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, UUID.randomUUID().toString());
                statement.setString(2, event.tenantId());
                statement.setString(3, event.companyId());
                statement.setString(4, "SYIRKAH_AGREEMENT");
                statement.setString(5, event.agreementId());
                statement.setLong(6, event.aggregateSequence());
                statement.setString(7, "SyirkahCalculationApplied");
                statement.setInt(8, 1);
                statement.setString(9, payload);
                statement.setTimestamp(10, Timestamp.from(event.occurredAt()));
                statement.executeUpdate();
            } catch (SQLException failure) {
                throw persistence("Unable to enqueue Syirkah application event", failure);
            }
        }

        private long nextSequence(String tenant, String company, String agreement) {
            String sql = """
                    INSERT INTO syirkah_agreement_sequence
                    (tenant_id, company_id, agreement_id, last_sequence)
                    VALUES (?, ?, ?, 1)
                    ON CONFLICT (tenant_id, company_id, agreement_id)
                    DO UPDATE SET last_sequence = syirkah_agreement_sequence.last_sequence + 1
                    RETURNING last_sequence
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, tenant);
                statement.setString(2, company);
                statement.setString(3, agreement);
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) throw new SQLException("sequence upsert returned no row");
                    return rows.getLong(1);
                }
            } catch (SQLException failure) {
                throw persistence("Unable to allocate Syirkah aggregate sequence", failure);
            }
        }

        private void requireScope() {
            if (tenantId == null || companyId == null)
                throw new IllegalStateException("tenant/company scope must be established before evidence access");
        }

        private void scope(String tenant, String company) {
            if (tenantId != null) {
                if (!tenantId.equals(tenant) || !companyId.equals(company))
                    throw new IllegalStateException("one transaction cannot cross tenant/company scope");
                return;
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT set_config('app.tenant_id', ?, true), set_config('app.company_id', ?, true)")) {
                statement.setString(1, tenant);
                statement.setString(2, company);
                statement.execute();
                tenantId = tenant;
                companyId = company;
            } catch (SQLException failure) {
                throw persistence("Unable to establish transaction-local RLS scope", failure);
            }
        }
    }

    /**
     * Integration seam for canonical agreement and approval owners.
     * Implementations MUST use the supplied connection, tenant/company scope,
     * and row/version locks (or immutable version predicates) so validation
     * cannot race the partner movement commit. They must not open another
     * connection or silently fall back to an unscoped read.
     */
    public interface TransactionalEvidenceReader {
        AgreementState findAgreementForUpdate(Connection connection, String tenantId,
                                              String companyId, String agreementId) throws SQLException;
        ApprovalEvidence findApprovalForUpdate(Connection connection, String tenantId,
                                                String companyId, String approvalId) throws SQLException;
    }

    private static String json(String key, String value) {
        return "\"" + escape(key) + "\":\"" + escape(value) + "\"";
    }

    private static String nullableJson(String key, String value) {
        return value == null ? "\"" + escape(key) + "\":null" : json(key, value);
    }

    private static String escape(String value) {
        StringBuilder escaped = new StringBuilder(value.length() + 16);
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (c < 0x20) escaped.append(String.format("\\u%04x", (int) c));
                    else escaped.append(c);
                }
            }
        }
        return escaped.toString();
    }

    private static void rollback(Connection connection, Throwable failure) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    private static PersistenceException persistence(String message, SQLException failure) {
        return new PersistenceException(message, failure);
    }

    /**
     * Readers must execute SELECT ... FOR UPDATE (or an equivalent immutable
     * version check) on the supplied transaction-bound connection.
     */
    @FunctionalInterface
    public interface AgreementReader {
        AgreementState findForUpdate(Connection connection, String tenantId, String companyId,
                                     String agreementId) throws SQLException;
    }

    @FunctionalInterface
    public interface ApprovalReader {
        ApprovalEvidence findForUpdate(Connection connection, String tenantId, String companyId,
                                       String approvalId) throws SQLException;
    }

    public static final class PersistenceException extends RuntimeException {
        public PersistenceException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}

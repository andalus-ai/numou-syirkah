package tech.kayys.numou.syirkah.persistence.jdbc;

import tech.kayys.numou.syirkah.application.calculation.CalculationApprovalEvidenceStore;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;

/** PostgreSQL persistence for immutable approval and append-only revocation evidence. */
public final class JdbcCalculationApprovalEvidenceStore implements CalculationApprovalEvidenceStore {
    private final DataSource dataSource;

    public JdbcCalculationApprovalEvidenceStore(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    @Override
    public void record(ApprovalEvidence evidence) {
        Objects.requireNonNull(evidence, "evidence");
        inTransaction(evidence.tenantId(), evidence.companyId(), connection -> {
            String sql = """
                    INSERT INTO syirkah_calculation_approval_evidence
                    (tenant_id, company_id, approval_id, calculation_id, calculation_hash,
                     agreement_id, agreement_revision, policy_id, policy_version, approved_by, approved_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (tenant_id, company_id, approval_id) DO NOTHING
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, evidence.tenantId());
                statement.setString(2, evidence.companyId());
                statement.setString(3, evidence.approvalId());
                statement.setString(4, evidence.calculationId());
                statement.setString(5, evidence.calculationHash());
                statement.setString(6, evidence.agreementId());
                statement.setInt(7, evidence.agreementRevision());
                statement.setString(8, evidence.policyId());
                statement.setString(9, evidence.policyVersion());
                statement.setString(10, evidence.approvedBy());
                statement.setTimestamp(11, Timestamp.from(evidence.approvedAt()));
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT calculation_id, calculation_hash, agreement_id, agreement_revision,
                           policy_id, policy_version, approved_by, approved_at
                    FROM syirkah_calculation_approval_evidence
                    WHERE tenant_id = ? AND company_id = ? AND approval_id = ?
                    FOR UPDATE
                    """)) {
                statement.setString(1, evidence.tenantId());
                statement.setString(2, evidence.companyId());
                statement.setString(3, evidence.approvalId());
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next() || !evidence.calculationId().equals(rows.getString(1))
                            || !evidence.calculationHash().equals(rows.getString(2))
                            || !evidence.agreementId().equals(rows.getString(3))
                            || evidence.agreementRevision() != rows.getInt(4)
                            || !evidence.policyId().equals(rows.getString(5))
                            || !evidence.policyVersion().equals(rows.getString(6))
                            || !evidence.approvedBy().equals(rows.getString(7))
                            || !evidence.approvedAt().equals(rows.getTimestamp(8).toInstant())) {
                        throw new ApprovalEvidenceConflictException(
                                "approval ID is already bound to different immutable evidence");
                    }
                }
            }
            return null;
        });
    }

    @Override
    public void revoke(String tenantId, String companyId, String approvalId, String revocationId,
                       String revokedBy, Instant revokedAt, String reason) {
        required(tenantId, "tenantId");
        required(companyId, "companyId");
        required(approvalId, "approvalId");
        required(revocationId, "revocationId");
        required(revokedBy, "revokedBy");
        Instant normalizedRevokedAt = Objects.requireNonNull(revokedAt, "revokedAt").truncatedTo(ChronoUnit.MICROS);
        required(reason, "reason");
        inTransaction(tenantId, companyId, connection -> {
            // Serialize revocation against materialization's FOR UPDATE lock.
            try (PreparedStatement lock = connection.prepareStatement("""
                    SELECT approval_id FROM syirkah_calculation_approval_evidence
                    WHERE tenant_id = ? AND company_id = ? AND approval_id = ?
                    FOR UPDATE
                    """)) {
                lock.setString(1, tenantId);
                lock.setString(2, companyId);
                lock.setString(3, approvalId);
                try (ResultSet rows = lock.executeQuery()) {
                    if (!rows.next()) throw new UnknownApprovalEvidenceException("approval evidence does not exist");
                }
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO syirkah_calculation_approval_revocation
                    (tenant_id, company_id, approval_id, revocation_id, revoked_by, revoked_at, reason)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    ON CONFLICT (tenant_id, company_id, approval_id) DO NOTHING
                    """)) {
                statement.setString(1, tenantId);
                statement.setString(2, companyId);
                statement.setString(3, approvalId);
                statement.setString(4, revocationId);
                statement.setString(5, revokedBy);
                statement.setTimestamp(6, Timestamp.from(normalizedRevokedAt));
                statement.setString(7, reason);
                statement.executeUpdate();
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT revocation_id, revoked_by, revoked_at, reason
                    FROM syirkah_calculation_approval_revocation
                    WHERE tenant_id = ? AND company_id = ? AND approval_id = ?
                    """)) {
                statement.setString(1, tenantId);
                statement.setString(2, companyId);
                statement.setString(3, approvalId);
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next() || !revocationId.equals(rows.getString(1))
                            || !revokedBy.equals(rows.getString(2))
                            || !normalizedRevokedAt.equals(rows.getTimestamp(3).toInstant())
                            || !reason.equals(rows.getString(4))) {
                        throw new ApprovalEvidenceConflictException(
                                "approval already has different immutable revocation evidence");
                    }
                }
            }
            return null;
        });
    }

    private void inTransaction(String tenant, String company, SqlWork<Void> work) {
        try (Connection connection = dataSource.getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            try {
                connection.setAutoCommit(false);
                try (PreparedStatement scope = connection.prepareStatement(
                        "SELECT set_config('app.tenant_id', ?, true), set_config('app.company_id', ?, true)")) {
                    scope.setString(1, tenant);
                    scope.setString(2, company);
                    scope.execute();
                }
                work.run(connection);
                connection.commit();
            } catch (RuntimeException | SQLException | Error failure) {
                try { connection.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                if (failure instanceof RuntimeException runtime) throw runtime;
                if (failure instanceof Error error) throw error;
                throw new JdbcPartnerEconomicLedgerStore.PersistenceException(
                        "Unable to persist calculation approval evidence", failure);
            } finally {
                try { connection.setAutoCommit(autoCommit); } catch (SQLException ignored) { }
            }
        } catch (SQLException failure) {
            throw new JdbcPartnerEconomicLedgerStore.PersistenceException(
                    "Unable to acquire approval evidence database connection", failure);
        }
    }

    @FunctionalInterface
    private interface SqlWork<T> { T run(Connection connection) throws SQLException; }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.trim();
    }

    public static final class ApprovalEvidenceConflictException extends RuntimeException {
        public ApprovalEvidenceConflictException(String message) { super(message); }
    }
    public static final class UnknownApprovalEvidenceException extends RuntimeException {
        public UnknownApprovalEvidenceException(String message) { super(message); }
    }
}

package tech.kayys.numou.syirkah.persistence.jdbc;

import tech.kayys.numou.syirkah.application.governance.CalculationApprovalEvidence;
import tech.kayys.numou.syirkah.application.governance.CalculationApprovalEvidenceStore;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** PostgreSQL immutable evidence journal and fenced current-decision projection. */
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
    public ApplyResult apply(CalculationApprovalEvidence evidence) {
        Objects.requireNonNull(evidence, "evidence");
        return transaction(evidence.tenantId(), evidence.companyId(), connection -> {
            lock(connection, evidence.tenantId(), evidence.companyId(), evidence.calculationId());

            String existingHash = findEventHash(connection, evidence);
            if (existingHash != null) {
                if (!existingHash.equals(evidence.sourceEventHash()))
                    throw new EventIdentityConflictException("Governance event ID was replayed with different content");
                return ApplyResult.DUPLICATE;
            }

            UUID currentDecision = findCurrentDecision(connection, evidence);
            if (currentDecision == null && evidence.supersedesDecisionId() != null)
                throw new SupersessionConflictException("first calculation decision cannot supersede a missing decision");
            if (currentDecision != null && !currentDecision.equals(evidence.supersedesDecisionId()))
                throw new SupersessionConflictException("new Governance decision must explicitly supersede the current decision");

            insertEvidence(connection, evidence);
            advanceCurrent(connection, evidence);
            return ApplyResult.APPLIED;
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
    public Optional<CalculationApprovalEvidence> findCurrent(String tenantId, String companyId,
                                                               String calculationId) {
        require(tenantId, "tenantId");
        require(companyId, "companyId");
        require(calculationId, "calculationId");
        return transaction(tenantId, companyId, connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    SELECT e.event_id, e.decision_id, e.tenant_id, e.company_id, e.calculation_id,
                           e.calculation_hash, e.agreement_id, e.agreement_revision,
                           e.sharia_policy_id, e.sharia_policy_version, e.evidence_state,
                           e.decided_by, e.decided_at, e.decision_revision,
                           e.supersedes_decision_id, e.source_event_hash, e.recorded_at
                    FROM syirkah_calculation_approval_current c
                    JOIN syirkah_governance_decision_evidence e
                      ON e.tenant_id = c.tenant_id AND e.company_id = c.company_id
                     AND e.calculation_id = c.calculation_id
                     AND e.decision_id = c.current_decision_id
                    WHERE c.tenant_id = ? AND c.company_id = ? AND c.calculation_id = ?
                    """)) {
                statement.setString(1, tenantId);
                statement.setString(2, companyId);
                statement.setString(3, calculationId);
                try (ResultSet rows = statement.executeQuery()) {
                    return rows.next() ? Optional.of(read(rows)) : Optional.empty();
                }
            }
        });
    }

    private static String findEventHash(Connection connection, CalculationApprovalEvidence evidence)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT source_event_hash
                FROM syirkah_governance_decision_evidence
                WHERE tenant_id = ? AND company_id = ? AND event_id = ?
                """)) {
            statement.setString(1, evidence.tenantId());
            statement.setString(2, evidence.companyId());
            statement.setObject(3, evidence.eventId());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    private static UUID findCurrentDecision(Connection connection, CalculationApprovalEvidence evidence)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT current_decision_id
                FROM syirkah_calculation_approval_current
                WHERE tenant_id = ? AND company_id = ? AND calculation_id = ?
                FOR UPDATE
                """)) {
            statement.setString(1, evidence.tenantId());
            statement.setString(2, evidence.companyId());
            statement.setString(3, evidence.calculationId());
            try (ResultSet rows = statement.executeQuery()) {
                return rows.next() ? rows.getObject(1, UUID.class) : null;
            }
        }
    }

    private static void insertEvidence(Connection connection, CalculationApprovalEvidence evidence)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO syirkah_governance_decision_evidence
                (tenant_id, company_id, calculation_id, event_id, decision_id, calculation_hash,
                 agreement_id, agreement_revision, sharia_policy_id, sharia_policy_version,
                 evidence_state, decided_by, decided_at, decision_revision, supersedes_decision_id,
                 source_event_hash, recorded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, evidence.tenantId());
            statement.setString(2, evidence.companyId());
            statement.setString(3, evidence.calculationId());
            statement.setObject(4, evidence.eventId());
            statement.setObject(5, evidence.decisionId());
            statement.setString(6, evidence.calculationHash());
            statement.setString(7, evidence.agreementId());
            statement.setInt(8, evidence.agreementRevision());
            statement.setString(9, evidence.shariaPolicyId());
            statement.setString(10, evidence.shariaPolicyVersion());
            statement.setString(11, evidence.state().name());
            statement.setString(12, evidence.decidedBy());
            statement.setTimestamp(13, Timestamp.from(evidence.decidedAt()));
            statement.setInt(14, evidence.decisionRevision());
            statement.setObject(15, evidence.supersedesDecisionId());
            statement.setString(16, evidence.sourceEventHash());
            statement.setTimestamp(17, Timestamp.from(evidence.recordedAt()));
            statement.executeUpdate();
        }
    }

    private static void advanceCurrent(Connection connection, CalculationApprovalEvidence evidence)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO syirkah_calculation_approval_current
                    (tenant_id, company_id, calculation_id, current_decision_id, evidence_state, updated_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (tenant_id, company_id, calculation_id)
                DO UPDATE SET current_decision_id = EXCLUDED.current_decision_id,
                              evidence_state = EXCLUDED.evidence_state,
                              updated_at = EXCLUDED.updated_at
                """)) {
            statement.setString(1, evidence.tenantId());
            statement.setString(2, evidence.companyId());
            statement.setString(3, evidence.calculationId());
            statement.setObject(4, evidence.decisionId());
            statement.setString(5, evidence.state().name());
            statement.setTimestamp(6, Timestamp.from(evidence.recordedAt()));
            statement.executeUpdate();
        }
    }

    private static CalculationApprovalEvidence read(ResultSet rows) throws SQLException {
        return new CalculationApprovalEvidence(
                rows.getObject("event_id", UUID.class), rows.getObject("decision_id", UUID.class),
                rows.getString("tenant_id"), rows.getString("company_id"), rows.getString("calculation_id"),
                rows.getString("calculation_hash"), rows.getString("agreement_id"),
                rows.getInt("agreement_revision"), rows.getString("sharia_policy_id"),
                rows.getString("sharia_policy_version"),
                CalculationApprovalEvidence.State.valueOf(rows.getString("evidence_state")),
                rows.getString("decided_by"), rows.getTimestamp("decided_at").toInstant(),
                rows.getInt("decision_revision"), rows.getObject("supersedes_decision_id", UUID.class),
                rows.getString("source_event_hash"), rows.getTimestamp("recorded_at").toInstant());
    }

    private static void lock(Connection connection, String tenantId, String companyId, String calculationId)
            throws SQLException {
        String key = "governance-approval|" + tenantId.length() + ":" + tenantId + "|"
                + companyId.length() + ":" + companyId + "|" + calculationId.length() + ":" + calculationId;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
            statement.setString(1, key);
            statement.execute();
        }
    }

    private <T> T transaction(String tenantId, String companyId, SqlWork<T> work) {
        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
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

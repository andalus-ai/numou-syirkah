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

/** PostgreSQL immutable Governance decision journal and current authorization head. */
public final class JdbcCalculationApprovalEvidenceStore implements CalculationApprovalEvidenceStore {
    private final DataSource dataSource;

    public JdbcCalculationApprovalEvidenceStore(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
    }

    @Override
    public ApplyResult apply(CalculationApprovalEvidence evidence) {
        Objects.requireNonNull(evidence, "evidence");
        return transaction(evidence.tenantId(), evidence.companyId(), connection -> {
            lock(connection, evidence.tenantId(), evidence.companyId(), evidence.calculationId());
            String existingHash = findEventHash(connection, evidence);
            if (existingHash != null) {
                if (!existingHash.equals(evidence.sourceEventHash())) {
                    throw new EventIdentityConflictException("Governance event ID was replayed with different content");
                }
                return ApplyResult.DUPLICATE;
            }
            UUID current = findCurrentDecision(connection, evidence);
            if (current == null && evidence.supersedesDecisionId() != null) {
                throw new SupersessionConflictException("first calculation decision cannot supersede a missing decision");
            }
            if (current != null && !current.equals(evidence.supersedesDecisionId())) {
                throw new SupersessionConflictException("new Governance decision must explicitly supersede the current decision");
            }
            insertEvidence(connection, evidence);
            advanceCurrent(connection, evidence);
            return ApplyResult.APPLIED;
        });
    }

    @Override
    public Optional<CalculationApprovalEvidence> findCurrent(String tenantId, String companyId, String calculationId) {
        required(tenantId, "tenantId");
        required(companyId, "companyId");
        required(calculationId, "calculationId");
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

    private static String findEventHash(Connection connection, CalculationApprovalEvidence evidence) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT source_event_hash FROM syirkah_governance_decision_evidence
                WHERE tenant_id = ? AND company_id = ? AND event_id = ?
                """)) {
            statement.setString(1, evidence.tenantId());
            statement.setString(2, evidence.companyId());
            statement.setObject(3, evidence.eventId());
            try (ResultSet rows = statement.executeQuery()) { return rows.next() ? rows.getString(1) : null; }
        }
    }

    private static UUID findCurrentDecision(Connection connection, CalculationApprovalEvidence evidence) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT current_decision_id FROM syirkah_calculation_approval_current
                WHERE tenant_id = ? AND company_id = ? AND calculation_id = ? FOR UPDATE
                """)) {
            statement.setString(1, evidence.tenantId());
            statement.setString(2, evidence.companyId());
            statement.setString(3, evidence.calculationId());
            try (ResultSet rows = statement.executeQuery()) { return rows.next() ? rows.getObject(1, UUID.class) : null; }
        }
    }

    private static void insertEvidence(Connection connection, CalculationApprovalEvidence e) throws SQLException {
        try (PreparedStatement s = connection.prepareStatement("""
                INSERT INTO syirkah_governance_decision_evidence
                (tenant_id, company_id, calculation_id, event_id, decision_id, calculation_hash,
                 agreement_id, agreement_revision, sharia_policy_id, sharia_policy_version,
                 evidence_state, decided_by, decided_at, decision_revision, supersedes_decision_id,
                 source_event_hash, recorded_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            s.setString(1,e.tenantId()); s.setString(2,e.companyId()); s.setString(3,e.calculationId());
            s.setObject(4,e.eventId()); s.setObject(5,e.decisionId()); s.setString(6,e.calculationHash());
            s.setString(7,e.agreementId()); s.setInt(8,e.agreementRevision()); s.setString(9,e.shariaPolicyId());
            s.setString(10,e.shariaPolicyVersion()); s.setString(11,e.state().name()); s.setString(12,e.decidedBy());
            s.setTimestamp(13,Timestamp.from(e.decidedAt())); s.setInt(14,e.decisionRevision());
            s.setObject(15,e.supersedesDecisionId()); s.setString(16,e.sourceEventHash());
            s.setTimestamp(17,Timestamp.from(e.recordedAt())); s.executeUpdate();
        }
    }

    private static void advanceCurrent(Connection connection, CalculationApprovalEvidence e) throws SQLException {
        try (PreparedStatement s = connection.prepareStatement("""
                INSERT INTO syirkah_calculation_approval_current
                    (tenant_id, company_id, calculation_id, current_decision_id, evidence_state, updated_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (tenant_id, company_id, calculation_id)
                DO UPDATE SET current_decision_id = EXCLUDED.current_decision_id,
                              evidence_state = EXCLUDED.evidence_state, updated_at = EXCLUDED.updated_at
                """)) {
            s.setString(1,e.tenantId()); s.setString(2,e.companyId()); s.setString(3,e.calculationId());
            s.setObject(4,e.decisionId()); s.setString(5,e.state().name());
            s.setTimestamp(6,Timestamp.from(e.recordedAt())); s.executeUpdate();
        }
    }

    private static CalculationApprovalEvidence read(ResultSet r) throws SQLException {
        return new CalculationApprovalEvidence(r.getObject("event_id",UUID.class), r.getObject("decision_id",UUID.class),
                r.getString("tenant_id"),r.getString("company_id"),r.getString("calculation_id"),
                r.getString("calculation_hash"),r.getString("agreement_id"),r.getInt("agreement_revision"),
                r.getString("sharia_policy_id"),r.getString("sharia_policy_version"),
                CalculationApprovalEvidence.State.valueOf(r.getString("evidence_state")),r.getString("decided_by"),
                r.getTimestamp("decided_at").toInstant(),r.getInt("decision_revision"),
                r.getObject("supersedes_decision_id",UUID.class),r.getString("source_event_hash"),
                r.getTimestamp("recorded_at").toInstant());
    }

    private static void lock(Connection c, String tenant, String company, String calculation) throws SQLException {
        String key = "governance-approval|" + tenant.length()+":"+tenant+"|"+company.length()+":"+company+"|"+calculation.length()+":"+calculation;
        try (PreparedStatement s=c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
            s.setString(1,key); s.execute();
        }
    }

    private <T> T transaction(String tenant, String company, SqlWork<T> work) {
        try (Connection c=dataSource.getConnection()) {
            boolean previous=c.getAutoCommit();
            try {
                c.setAutoCommit(false);
                try (PreparedStatement s=c.prepareStatement("SELECT set_config('app.tenant_id', ?, true), set_config('app.company_id', ?, true)")) {
                    s.setString(1,tenant); s.setString(2,company); s.execute();
                }
                T result=work.run(c); c.commit(); return result;
            } catch (RuntimeException | SQLException | Error failure) {
                try { c.rollback(); } catch (SQLException rollback) { failure.addSuppressed(rollback); }
                if (failure instanceof RuntimeException e) throw e;
                if (failure instanceof Error e) throw e;
                throw new JdbcPartnerEconomicLedgerStore.PersistenceException("Unable to persist Governance approval evidence",failure);
            } finally { try { c.setAutoCommit(previous); } catch (SQLException ignored) { } }
        } catch (SQLException failure) {
            throw new JdbcPartnerEconomicLedgerStore.PersistenceException("Unable to acquire approval evidence connection",failure);
        }
    }

    @FunctionalInterface private interface SqlWork<T> { T run(Connection connection) throws SQLException; }
    private static String required(String v,String n) { Objects.requireNonNull(v,n); if(v.isBlank()) throw new IllegalArgumentException(n+" must not be blank"); return v.trim(); }

    public static final class EventIdentityConflictException extends RuntimeException { public EventIdentityConflictException(String m){super(m);} }
    public static final class SupersessionConflictException extends RuntimeException { public SupersessionConflictException(String m){super(m);} }
}

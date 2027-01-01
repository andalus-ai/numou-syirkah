package tech.kayys.numou.syirkah.persistence.jdbc;

import tech.kayys.numou.syirkah.application.calculation.ApplyCalculationSnapshot;
import tech.kayys.numou.syirkah.application.calculation.CalculationMaterializationStore;
import tech.kayys.numou.syirkah.application.ledger.PartnerEconomicLedgerStore;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;
import tech.kayys.numou.syirkah.domain.ledger.PartnerEconomicMovement;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/**
 * Atomically validates the current Governance decision and agreement eligibility,
 * then appends the calculation's partner movements and outbox event.
 */
public final class JdbcCalculationMaterializationStore implements CalculationMaterializationStore {
    private final DataSource dataSource;
    private final JdbcPartnerEconomicLedgerStore ledgerStore;
    private final AgreementEligibilityPort agreementEligibility;

    public JdbcCalculationMaterializationStore(
            DataSource dataSource, AgreementEligibilityPort agreementEligibility) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.ledgerStore = new JdbcPartnerEconomicLedgerStore(dataSource);
        this.agreementEligibility = Objects.requireNonNull(agreementEligibility, "agreementEligibility");
    }

    @Override
    public PartnerEconomicLedgerStore.AppendReceipt materialize(
            ApplyCalculationSnapshot application, PartnerEconomicLedgerStore.AppendCommand command) {
        Objects.requireNonNull(application, "application");
        Objects.requireNonNull(command, "command");
        validateEnvelope(application, command);

        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            try {
                connection.setAutoCommit(false);
                setScope(connection, application.tenantId(), application.companyId());

                // Serialize against Governance decision supersession/rejection.
                lockApproval(connection, application.tenantId(), application.companyId(),
                        application.calculation().calculationId());

                // A committed retry remains replayable after a later approval revocation.
                PartnerEconomicLedgerStore.AppendReceipt existing =
                        ledgerStore.findExistingWithinTransaction(connection, command);
                if (existing != null) {
                    connection.commit();
                    return existing;
                }

                assertPersistedSnapshot(connection, application.calculation());
                assertCurrentApproval(connection, application);
                agreementEligibility.assertEligible(connection, application, command);

                PartnerEconomicLedgerStore.AppendReceipt receipt =
                        ledgerStore.appendWithinTransaction(connection, command);
                connection.commit();
                return receipt;
            } catch (RuntimeException | SQLException | Error failure) {
                try { connection.rollback(); }
                catch (SQLException rollbackFailure) { failure.addSuppressed(rollbackFailure); }
                if (failure instanceof RuntimeException runtime) throw runtime;
                if (failure instanceof Error error) throw error;
                throw new JdbcPartnerEconomicLedgerStore.PersistenceException(
                        "Unable to atomically materialize approved calculation", failure);
            } finally {
                try { connection.setAutoCommit(previousAutoCommit); }
                catch (SQLException ignored) { }
            }
        } catch (SQLException failure) {
            throw new JdbcPartnerEconomicLedgerStore.PersistenceException(
                    "Unable to acquire calculation materialization connection", failure);
        }
    }

    private static void validateEnvelope(
            ApplyCalculationSnapshot application, PartnerEconomicLedgerStore.AppendCommand command) {
        CalculationSnapshot snapshot = application.calculation();
        if (!snapshot.hasValidContentHash()
                || !application.tenantId().equals(command.tenantId())
                || !application.companyId().equals(command.companyId())
                || !snapshot.agreementId().equals(command.agreementId())
                || !snapshot.currencyCode().equalsIgnoreCase(command.currencyCode())
                || snapshot.currencyScale() != command.currencyScale()
                || !application.idempotencyKey().equals(command.idempotencyKey())
                || !application.requestedAt().equals(command.occurredAt())) {
            throw new MaterializationConflictException("append command does not match calculation application");
        }
        PartnerEconomicMovement.MovementType expectedType = switch (snapshot.resultType()) {
            case PROFIT -> PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT;
            case LOSS -> PartnerEconomicMovement.MovementType.LOSS_ALLOCATION;
            default -> throw new MaterializationConflictException(
                    "only approved profit/loss calculations can create partner economic movements");
        };
        if (command.movements().size() != snapshot.allocations().size())
            throw new MaterializationConflictException("movement count differs from immutable calculation allocations");

        String approvalId = application.approval().approvalId();
        String source = "calculation:" + snapshot.calculationId() + ":approval:" + approvalId;
        String evidence = "syirkah-calculation://" + snapshot.calculationId() + "/" + snapshot.contentHash();
        String expectedFingerprint = digest("append-calculation:v1", snapshot.tenantId(), snapshot.companyId(),
                snapshot.calculationId(), snapshot.contentHash(), approvalId,
                Long.toString(command.expectedLastSequence()));
        String expectedEventId = "syirkah-ledger-event-" + digest("event", snapshot.contentHash(), approvalId);
        if (!command.requestFingerprint().equals(expectedFingerprint) || !command.eventId().equals(expectedEventId))
            throw new MaterializationConflictException("append idempotency identity is not bound to this calculation and approval");
        for (int i = 0; i < snapshot.allocations().size(); i++) {
            var allocation = snapshot.allocations().get(i);
            var movement = command.movements().get(i);
            if (!movement.tenantId().equals(snapshot.tenantId())
                    || !movement.companyId().equals(snapshot.companyId())
                    || !movement.agreementId().equals(snapshot.agreementId())
                    || movement.agreementRevision() != snapshot.agreementRevision()
                    || !movement.partyId().equals(allocation.partyId())
                    || movement.amount().compareTo(allocation.amount()) != 0
                    || movement.type() != expectedType
                    || movement.reversalOfMovementId() != null
                    || !movement.movementId().equals("syirkah-movement-" + digest(
                            "movement", snapshot.contentHash(), approvalId, expectedType.name(), allocation.partyId()))
                    || !movement.currencyCode().equalsIgnoreCase(snapshot.currencyCode())
                    || movement.currencyScale() != snapshot.currencyScale()
                    || !movement.sourceReference().equals(source)
                    || !movement.sourceContentHash().equals(snapshot.contentHash())
                    || !movement.evidenceReference().equals(evidence)
                    || !movement.occurredAt().equals(application.requestedAt())) {
                throw new MaterializationConflictException(
                        "movement provenance or amount differs from the immutable calculation allocation");
            }
        }
    }

    private static void assertPersistedSnapshot(Connection connection, CalculationSnapshot snapshot)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT agreement_id, agreement_revision, sharia_policy_id, sharia_policy_version,
                       currency_code, currency_scale, content_hash
                FROM syirkah_calculation_snapshot
                WHERE tenant_id = ? AND company_id = ? AND calculation_id = ?
                """)) {
            statement.setString(1, snapshot.tenantId());
            statement.setString(2, snapshot.companyId());
            statement.setString(3, snapshot.calculationId());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()
                        || !snapshot.agreementId().equals(rows.getString(1))
                        || snapshot.agreementRevision() != rows.getInt(2)
                        || !snapshot.shariaPolicyId().equals(rows.getString(3))
                        || !snapshot.shariaPolicyVersion().equals(rows.getString(4))
                        || !snapshot.currencyCode().equalsIgnoreCase(rows.getString(5).trim())
                        || snapshot.currencyScale() != rows.getInt(6)
                        || !snapshot.contentHash().equals(rows.getString(7).trim())) {
                    throw new MaterializationConflictException(
                            "calculation is not the persisted immutable snapshot for this tenant/company");
                }
            }
        }
    }

    private static void assertCurrentApproval(Connection connection, ApplyCalculationSnapshot application)
            throws SQLException {
        CalculationSnapshot snapshot = application.calculation();
        UUID approvalId;
        try {
            approvalId = UUID.fromString(application.approval().approvalId());
        } catch (IllegalArgumentException invalid) {
            throw new MaterializationNotApprovedException("approval ID is not a Governance decision UUID");
        }

        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT e.decision_id, e.calculation_hash, e.agreement_id, e.agreement_revision,
                       e.sharia_policy_id, e.sharia_policy_version, e.evidence_state,
                       e.decided_by, e.decided_at, c.evidence_state
                FROM syirkah_calculation_approval_current c
                JOIN syirkah_governance_decision_evidence e
                  ON e.tenant_id = c.tenant_id AND e.company_id = c.company_id
                 AND e.calculation_id = c.calculation_id
                 AND e.decision_id = c.current_decision_id
                WHERE c.tenant_id = ? AND c.company_id = ? AND c.calculation_id = ?
                FOR UPDATE OF c, e
                """)) {
            statement.setString(1, application.tenantId());
            statement.setString(2, application.companyId());
            statement.setString(3, snapshot.calculationId());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next())
                    throw new MaterializationNotApprovedException("no current Governance decision exists");
                if (!approvalId.equals(rows.getObject(1, UUID.class))
                        || !"APPROVED".equals(rows.getString(7))
                        || !snapshot.contentHash().equals(rows.getString(2).trim())
                        || !snapshot.agreementId().equals(rows.getString(3))
                        || snapshot.agreementRevision() != rows.getInt(4)
                        || !snapshot.shariaPolicyId().equals(rows.getString(5))
                        || !snapshot.shariaPolicyVersion().equals(rows.getString(6))
                        || !application.approval().approvedBy().equals(rows.getString(8))
                        || !application.approval().approvedAt().equals(rows.getTimestamp(9).toInstant())
                        || !"APPROVED".equals(rows.getString(10))
                        || application.requestedAt().isBefore(rows.getTimestamp(9).toInstant())) {
                    throw new MaterializationNotApprovedException(
                            "current Governance decision does not authorize this exact calculation");
                }
                if (rows.next())
                    throw new MaterializationConflictException("multiple current Governance decisions found");
            }
        }
    }

    private static String digest(String... fields) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String field : fields) {
                byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void lockApproval(Connection connection, String tenant, String company, String calculation)
            throws SQLException {
        String key = "governance-approval|" + tenant.length() + ":" + tenant + "|"
                + company.length() + ":" + company + "|" + calculation.length() + ":" + calculation;
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")) {
            statement.setString(1, key);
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

    @FunctionalInterface
    public interface AgreementEligibilityPort {
        /** Check persisted agreement revision, period coverage and each partner's eligibility in this transaction. */
        void assertEligible(Connection connection, ApplyCalculationSnapshot application,
                            PartnerEconomicLedgerStore.AppendCommand command) throws SQLException;
    }

    public static class MaterializationConflictException extends RuntimeException {
        public MaterializationConflictException(String message) { super(message); }
    }
    public static class MaterializationNotApprovedException extends RuntimeException {
        public MaterializationNotApprovedException(String message) { super(message); }
    }
}

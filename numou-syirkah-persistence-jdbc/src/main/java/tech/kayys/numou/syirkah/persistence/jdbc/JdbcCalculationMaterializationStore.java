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
import java.time.temporal.ChronoUnit;

/**
 * Applies approved calculation movements while holding the approval evidence
 * row lock and the partner-ledger advisory locks in one PostgreSQL transaction.
 * Revocation uses the same approval-row lock, so it cannot race between
 * validation and durable ledger append.
 */
public final class JdbcCalculationMaterializationStore implements CalculationMaterializationStore {
    private final DataSource dataSource;
    private final JdbcPartnerEconomicLedgerStore ledgerStore;

    public JdbcCalculationMaterializationStore(DataSource dataSource) {
        this.dataSource = Objects.requireNonNull(dataSource, "dataSource");
        this.ledgerStore = new JdbcPartnerEconomicLedgerStore(dataSource);
    }

    @Override
    public PartnerEconomicLedgerStore.AppendReceipt materialize(
            ApplyCalculationSnapshot application,
            PartnerEconomicLedgerStore.AppendCommand appendCommand) {
        Objects.requireNonNull(application, "application");
        Objects.requireNonNull(appendCommand, "appendCommand");
        validateEnvelope(application, appendCommand);

        try (Connection connection = dataSource.getConnection()) {
            boolean previousAutoCommit = connection.getAutoCommit();
            try {
                connection.setAutoCommit(false);
                setScope(connection, application.tenantId(), application.companyId());
                PartnerEconomicLedgerStore.AppendReceipt existing =
                        ledgerStore.findExistingWithinTransaction(connection, appendCommand);
                if (existing != null) {
                    connection.commit();
                    return existing;
                }
                lockAndValidateApproval(connection, application);
                PartnerEconomicLedgerStore.AppendReceipt receipt =
                        ledgerStore.appendWithinTransaction(connection, appendCommand);
                connection.commit();
                return receipt;
            } catch (RuntimeException | SQLException | Error failure) {
                try { connection.rollback(); }
                catch (SQLException rollbackFailure) { failure.addSuppressed(rollbackFailure); }
                if (failure instanceof RuntimeException runtime) throw runtime;
                if (failure instanceof Error error) throw error;
                throw new JdbcPartnerEconomicLedgerStore.PersistenceException(
                        "Unable to materialize approved calculation into partner ledger", failure);
            } finally {
                try { connection.setAutoCommit(previousAutoCommit); } catch (SQLException ignored) { }
            }
        } catch (SQLException failure) {
            throw new JdbcPartnerEconomicLedgerStore.PersistenceException(
                    "Unable to acquire calculation materialization connection", failure);
        }
    }

    private static void validateEnvelope(ApplyCalculationSnapshot application,
                                         PartnerEconomicLedgerStore.AppendCommand command) {
        CalculationSnapshot calculation = application.calculation();
        ApplyCalculationSnapshot.Approval approval = application.approval();
        if (!calculation.hasValidContentHash())
            throw new MaterializationEvidenceException("calculation content hash is invalid");
        if (!application.tenantId().equals(command.tenantId())
                || !application.companyId().equals(command.companyId())
                || !calculation.agreementId().equals(command.agreementId())
                || !calculation.currencyCode().equals(command.currencyCode())
                || calculation.currencyScale() != command.currencyScale()
                || !application.idempotencyKey().equals(command.idempotencyKey())
                || !application.requestedAt().equals(command.occurredAt())) {
            throw new MaterializationEvidenceException("append command does not match calculation application envelope");
        }
        if (approval.state() != ApplyCalculationSnapshot.ApprovalState.APPROVED
                || !approval.calculationHash().equals(calculation.contentHash())
                || !approval.policyId().equals(calculation.shariaPolicyId())
                || !approval.policyVersion().equals(calculation.shariaPolicyVersion())
                || approval.approvedAt().isAfter(application.requestedAt())) {
            throw new MaterializationEvidenceException("application approval is not valid for this calculation");
        }
        PartnerEconomicMovement.MovementType expectedType = switch (calculation.resultType()) {
            case PROFIT -> PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT;
            case LOSS -> PartnerEconomicMovement.MovementType.LOSS_ALLOCATION;
            default -> throw new MaterializationEvidenceException(
                    "only approved profit/loss calculations can create economic movements");
        };
        if (command.movements().size() != calculation.allocations().size()) {
            throw new MaterializationEvidenceException("movement count does not match calculation allocations");
        }
        String expectedSource = "calculation:" + calculation.calculationId()
                + ":approval:" + approval.approvalId();
        String expectedEvidence = "syirkah-calculation://" + calculation.calculationId()
                + "/" + calculation.contentHash();
        String expectedFingerprint = digest("append-calculation:v1", calculation.tenantId(),
                calculation.companyId(), calculation.calculationId(), calculation.contentHash(),
                approval.approvalId(), Long.toString(command.expectedLastSequence()));
        String expectedEventId = "syirkah-ledger-event-"
                + digest("event", calculation.contentHash(), approval.approvalId());
        if (!command.requestFingerprint().equals(expectedFingerprint)
                || !command.eventId().equals(expectedEventId)) {
            throw new MaterializationEvidenceException("append idempotency metadata is not bound to this approval and calculation");
        }
        for (int i = 0; i < calculation.allocations().size(); i++) {
            var allocation = calculation.allocations().get(i);
            var movement = command.movements().get(i);
            if (!movement.sourceContentHash().equals(calculation.contentHash())
                    || !movement.agreementId().equals(calculation.agreementId())
                    || movement.agreementRevision() != calculation.agreementRevision()
                    || !movement.tenantId().equals(calculation.tenantId())
                    || !movement.companyId().equals(calculation.companyId())
                    || !movement.partyId().equals(allocation.partyId())
                    || movement.amount().compareTo(allocation.amount()) != 0
                    || movement.type() != expectedType
                    || !movement.currencyCode().equals(calculation.currencyCode())
                    || movement.currencyScale() != calculation.currencyScale()
                    || !movement.sourceReference().equals(expectedSource)
                    || !movement.evidenceReference().equals(expectedEvidence)
                    || !movement.movementId().equals("syirkah-movement-" + digest(
                            "movement", calculation.contentHash(), approval.approvalId(),
                            expectedType.name(), allocation.partyId()))
                    || !movement.occurredAt().equals(application.requestedAt())) {
                throw new MaterializationEvidenceException(
                        "economic movement does not exactly match its immutable calculation allocation");
            }
        }
    }

    private static void lockAndValidateApproval(Connection connection,
                                                ApplyCalculationSnapshot application) throws SQLException {
        ApplyCalculationSnapshot.Approval approval = application.approval();
        CalculationSnapshot calculation = application.calculation();
        String sql = """
                SELECT calculation_id, calculation_hash, agreement_id, agreement_revision,
                       policy_id, policy_version, approved_by, approved_at
                FROM syirkah_calculation_approval_evidence
                WHERE tenant_id = ? AND company_id = ? AND approval_id = ?
                FOR UPDATE
                """;
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, application.tenantId());
            statement.setString(2, application.companyId());
            statement.setString(3, approval.approvalId());
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) throw new MaterializationEvidenceException("durable approval evidence was not found");
                if (!calculation.calculationId().equals(rows.getString(1))
                        || !calculation.contentHash().equals(rows.getString(2))
                        || !calculation.agreementId().equals(rows.getString(3))
                        || calculation.agreementRevision() != rows.getInt(4)
                        || !calculation.shariaPolicyId().equals(rows.getString(5))
                        || !calculation.shariaPolicyVersion().equals(rows.getString(6))
                        || !approval.approvedBy().equals(rows.getString(7))
                        || !approval.approvedAt().truncatedTo(ChronoUnit.MICROS).equals(rows.getTimestamp(8).toInstant())) {
                    throw new MaterializationEvidenceException("durable approval evidence does not match the calculation");
                }
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT 1 FROM syirkah_calculation_approval_revocation
                WHERE tenant_id = ? AND company_id = ? AND approval_id = ?
                """)) {
            statement.setString(1, application.tenantId());
            statement.setString(2, application.companyId());
            statement.setString(3, approval.approvalId());
            try (ResultSet rows = statement.executeQuery()) {
                if (rows.next()) throw new MaterializationEvidenceException("calculation approval has been revoked");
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

    private static void setScope(Connection connection, String tenant, String company) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT set_config('app.tenant_id', ?, true), set_config('app.company_id', ?, true)")) {
            statement.setString(1, tenant);
            statement.setString(2, company);
            statement.execute();
        }
    }

    public static final class MaterializationEvidenceException extends RuntimeException {
        public MaterializationEvidenceException(String message) { super(message); }
    }
}

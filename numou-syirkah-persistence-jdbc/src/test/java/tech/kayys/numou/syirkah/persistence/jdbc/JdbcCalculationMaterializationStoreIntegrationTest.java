package tech.kayys.numou.syirkah.persistence.jdbc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.kayys.numou.syirkah.application.calculation.ApplyCalculationSnapshot;
import tech.kayys.numou.syirkah.application.calculation.CalculationApprovalEvidenceStore;
import tech.kayys.numou.syirkah.application.ledger.PartnerEconomicLedgerStore;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;
import tech.kayys.numou.syirkah.domain.ledger.PartnerEconomicMovement;

import javax.sql.DataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcCalculationMaterializationStoreIntegrationTest {
    private static final String TENANT = "materialize-tenant";
    private static final String COMPANY = "materialize-company";
    private static final String AGREEMENT = "materialize-agreement";
    private static final Instant APPROVED_AT = Instant.parse("2026-12-28T00:00:00Z");
    private static final Instant REQUESTED_AT = Instant.parse("2026-12-29T00:00:00Z");

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static DataSource admin;
    private static DataSource application;
    private JdbcCalculationApprovalEvidenceStore approvals;
    private JdbcCalculationMaterializationStore materializer;

    @BeforeAll
    static void migrate() throws Exception {
        PGSimpleDataSource adminSource = new PGSimpleDataSource();
        adminSource.setURL(POSTGRES.getJdbcUrl());
        adminSource.setUser(POSTGRES.getUsername());
        adminSource.setPassword(POSTGRES.getPassword());
        admin = adminSource;

        for (String migration : List.of(
                "db/migration/V001__syirkah_application.sql",
                "db/migration/V002__syirkah_agreement_sequence.sql",
                "db/migration/V003__syirkah_outbox_delivery.sql",
                "db/migration/V004__partner_economic_ledger.sql",
                "db/migration/V005__calculation_approval_evidence.sql")) {
            executeMigration(migration);
        }
        execute("CREATE ROLE syirkah_materialize_app LOGIN PASSWORD 'syirkah_materialize_app' NOSUPERUSER NOBYPASSRLS");
        execute("GRANT USAGE ON SCHEMA public TO syirkah_materialize_app");
        execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO syirkah_materialize_app");

        PGSimpleDataSource appSource = new PGSimpleDataSource();
        appSource.setURL(POSTGRES.getJdbcUrl());
        appSource.setUser("syirkah_materialize_app");
        appSource.setPassword("syirkah_materialize_app");
        application = appSource;
    }

    @BeforeEach
    void setUp() throws SQLException {
        approvals = new JdbcCalculationApprovalEvidenceStore(application);
        materializer = new JdbcCalculationMaterializationStore(application);
        try (Connection connection = application.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM syirkah_calculation_approval_revocation");
                statement.executeUpdate("DELETE FROM syirkah_calculation_approval_evidence");
                statement.executeUpdate("DELETE FROM syirkah_economic_command");
                statement.executeUpdate("DELETE FROM syirkah_outbox");
                statement.executeUpdate("DELETE FROM syirkah_economic_movement");
                statement.executeUpdate("DELETE FROM syirkah_economic_ledger_sequence");
            }
            connection.commit();
        }
    }

    @Test
    void validatesApprovalAndAppendsLedgerAndOutboxInOneTransaction() {
        Fixture fixture = fixture();
        approvals.record(fixture.evidence());

        PartnerEconomicLedgerStore.AppendReceipt receipt =
                materializer.materialize(fixture.application(), fixture.appendCommand());

        assertEquals(PartnerEconomicLedgerStore.AppendStatus.APPENDED, receipt.status());
        assertEquals(1, count("syirkah_economic_movement"));
        assertEquals(1, count("syirkah_economic_command"));
        assertEquals(1, count("syirkah_outbox"));
        assertEquals(1, count("syirkah_economic_ledger_sequence"));
    }

    @Test
    void rejectsRevokedApprovalBeforeAnyLedgerWrite() {
        Fixture fixture = fixture();
        approvals.record(fixture.evidence());
        approvals.revoke(TENANT, COMPANY, "approval-1", "revocation-1",
                "governance-reviewer", REQUESTED_AT, "decision withdrawn");

        assertThrows(JdbcCalculationMaterializationStore.MaterializationEvidenceException.class,
                () -> materializer.materialize(fixture.application(), fixture.appendCommand()));
        assertEquals(0, count("syirkah_economic_movement"));
        assertEquals(0, count("syirkah_economic_command"));
        assertEquals(0, count("syirkah_outbox"));
    }

    @Test
    void rejectsApprovalBoundToDifferentCalculationHash() {
        Fixture fixture = fixture();
        var evidence = fixture.evidence();
        approvals.record(new CalculationApprovalEvidenceStore.ApprovalEvidence(
                evidence.tenantId(), evidence.companyId(), evidence.approvalId(),
                evidence.calculationId(), "f".repeat(64), evidence.agreementId(),
                evidence.agreementRevision(), evidence.policyId(), evidence.policyVersion(),
                evidence.approvedBy(), evidence.approvedAt()));

        assertThrows(JdbcCalculationMaterializationStore.MaterializationEvidenceException.class,
                () -> materializer.materialize(fixture.application(), fixture.appendCommand()));
        assertEquals(0, count("syirkah_economic_movement"));
        assertEquals(0, count("syirkah_outbox"));
    }

    @Test
    void committedMaterializationRemainsIdempotentlyReplayableAfterApprovalRevocation() {
        Fixture fixture = fixture();
        approvals.record(fixture.evidence());
        var first = materializer.materialize(fixture.application(), fixture.appendCommand());
        approvals.revoke(TENANT, COMPANY, "approval-1", "revocation-after-commit",
                "governance-reviewer", REQUESTED_AT, "withdrawn after materialization");

        var replay = materializer.materialize(fixture.application(), fixture.appendCommand());

        assertEquals(PartnerEconomicLedgerStore.AppendStatus.APPENDED, first.status());
        assertEquals(PartnerEconomicLedgerStore.AppendStatus.ALREADY_APPENDED, replay.status());
        assertEquals(first.eventId(), replay.eventId());
        assertEquals(1, count("syirkah_economic_movement"));
        assertEquals(1, count("syirkah_outbox"));
    }

    @Test
    void rollsBackMovementSequenceAndIdempotencyWhenOutboxInsertFails() throws SQLException {
        Fixture fixture = fixture();
        approvals.record(fixture.evidence());
        try (Connection connection = application.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection);
            try (var statement = connection.prepareStatement("""
                    INSERT INTO syirkah_outbox
                    (event_id, tenant_id, company_id, aggregate_type, aggregate_id,
                     aggregate_sequence, event_type, schema_version, payload, occurred_at)
                    VALUES (?, ?, ?, 'TEST', 'collision', 1, 'SeedEvent', 1, '{}'::jsonb, ?)
                    """)) {
                statement.setString(1, fixture.appendCommand().eventId());
                statement.setString(2, TENANT);
                statement.setString(3, COMPANY);
                statement.setTimestamp(4, java.sql.Timestamp.from(REQUESTED_AT));
                statement.executeUpdate();
            }
            connection.commit();
        }

        assertThrows(JdbcPartnerEconomicLedgerStore.PersistenceException.class,
                () -> materializer.materialize(fixture.application(), fixture.appendCommand()));
        assertEquals(0, count("syirkah_economic_movement"));
        assertEquals(0, count("syirkah_economic_command"));
        assertEquals(0, count("syirkah_economic_ledger_sequence"));
        assertEquals(1, count("syirkah_outbox"));
    }

    @Test
    void rejectsMovementAmountThatDoesNotMatchSnapshotAllocation() {
        Fixture fixture = fixture();
        approvals.record(fixture.evidence());
        PartnerEconomicMovement altered = new PartnerEconomicMovement(
                "syirkah-movement-" + digest("movement", fixture.calculation().contentHash(), "approval-1", "PROFIT_ENTITLEMENT", "partner-1"), TENANT, COMPANY, AGREEMENT, 3, "partner-1",
                PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT, null,
                new BigDecimal("99.00"), "IDR", 2,
                "calculation:calculation-1:approval:approval-1", fixture.calculation().contentHash(),
                "syirkah-calculation://calculation-1/" + fixture.calculation().contentHash(),
                1, REQUESTED_AT);
        PartnerEconomicLedgerStore.AppendCommand alteredCommand = new PartnerEconomicLedgerStore.AppendCommand(
                TENANT, COMPANY, AGREEMENT, "IDR", 2, 0, "apply-calculation-1",
                fixture.appendCommand().requestFingerprint(), fixture.appendCommand().eventId(), REQUESTED_AT,
                "correlation-1", "causation-1", List.of(altered));

        assertThrows(JdbcCalculationMaterializationStore.MaterializationEvidenceException.class,
                () -> materializer.materialize(fixture.application(), alteredCommand));
        assertEquals(0, count("syirkah_economic_movement"));
        assertEquals(0, count("syirkah_outbox"));
    }

    @Test
    void approvalEvidenceCannotBeReboundToDifferentDecision() {
        Fixture fixture = fixture();
        approvals.record(fixture.evidence());
        var original = fixture.evidence();
        var conflict = new CalculationApprovalEvidenceStore.ApprovalEvidence(
                original.tenantId(), original.companyId(), original.approvalId(),
                original.calculationId(), original.calculationHash(), original.agreementId(),
                original.agreementRevision(), original.policyId(), "v-next",
                original.approvedBy(), original.approvedAt());

        assertThrows(JdbcCalculationApprovalEvidenceStore.ApprovalEvidenceConflictException.class,
                () -> approvals.record(conflict));
    }

    private static Fixture fixture() {
        CalculationSnapshot calculation = CalculationSnapshot.create(
                TENANT, COMPANY, "calculation-1", AGREEMENT, 3, "close-1",
                LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-27"),
                Instant.parse("2026-12-28T00:00:00Z"), "syirkah-allocation", "1.0",
                "policy-1", "v1", "IDR", 2, new BigDecimal("100.00"),
                CalculationSnapshot.ResultType.PROFIT, CalculationSnapshot.LossClassification.NONE,
                List.of(new CalculationSnapshot.AllocationLine("partner-1",
                        new BigDecimal("100.00"), "nisbah", "1.0")), List.of("close-evidence"));
        ApplyCalculationSnapshot.Approval approval = new ApplyCalculationSnapshot.Approval(
                "approval-1", ApplyCalculationSnapshot.ApprovalState.APPROVED,
                "reviewer-1", APPROVED_AT, calculation.contentHash(), "policy-1", "v1");
        ApplyCalculationSnapshot application = new ApplyCalculationSnapshot(
                TENANT, COMPANY, "actor-1", calculation, approval,
                "apply-calculation-1", REQUESTED_AT, "correlation-1", "causation-1");
        PartnerEconomicMovement movement = new PartnerEconomicMovement(
                "syirkah-movement-" + digest("movement", calculation.contentHash(), approval.approvalId(), "PROFIT_ENTITLEMENT", "partner-1"), TENANT, COMPANY, AGREEMENT, 3, "partner-1",
                PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT, null,
                new BigDecimal("100.00"), "IDR", 2,
                "calculation:calculation-1:approval:approval-1", calculation.contentHash(),
                "syirkah-calculation://calculation-1/" + calculation.contentHash(),
                1, REQUESTED_AT);
        PartnerEconomicLedgerStore.AppendCommand command = new PartnerEconomicLedgerStore.AppendCommand(
                TENANT, COMPANY, AGREEMENT, "IDR", 2, 0, "apply-calculation-1",
                digest("append-calculation:v1", TENANT, COMPANY, calculation.calculationId(), calculation.contentHash(), approval.approvalId(), "0"),
                "syirkah-ledger-event-" + digest("event", calculation.contentHash(), approval.approvalId()), REQUESTED_AT,
                "correlation-1", "causation-1", List.of(movement));
        return new Fixture(calculation, approval, application, command);
    }

    private record Fixture(CalculationSnapshot calculation,
                           ApplyCalculationSnapshot.Approval approval,
                           ApplyCalculationSnapshot application,
                           PartnerEconomicLedgerStore.AppendCommand appendCommand) {
        CalculationApprovalEvidenceStore.ApprovalEvidence evidence() {
            return new CalculationApprovalEvidenceStore.ApprovalEvidence(
                    TENANT, COMPANY, approval.approvalId(), calculation.calculationId(),
                    calculation.contentHash(), calculation.agreementId(), calculation.agreementRevision(),
                    calculation.shariaPolicyId(), calculation.shariaPolicyVersion(),
                    approval.approvedBy(), approval.approvedAt());
        }
    }

    private static String digest(String... fields) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256");
            for (String field : fields) {
                byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
                digest.update(java.nio.ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void executeMigration(String resource) throws IOException, SQLException {
        try (var input = JdbcCalculationMaterializationStoreIntegrationTest.class.getClassLoader()
                .getResourceAsStream(resource)) {
            if (input == null) throw new IOException("Missing migration " + resource);
            String sql = new String(input.readAllBytes(), StandardCharsets.UTF_8)
                    .replaceAll("(?m)^\\s*--.*$", "");
            for (String statement : sql.split(";")) if (!statement.isBlank()) execute(statement);
        }
    }

    private static void execute(String sql) throws SQLException {
        try (Connection connection = admin.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static long count(String table) {
        try (Connection connection = admin.getConnection(); Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
            rows.next();
            return rows.getLong(1);
        } catch (SQLException failure) {
            throw new IllegalStateException("Unable to count " + table, failure);
        }
    }

    private static void setScope(Connection connection) throws SQLException {
        try (var statement = connection.prepareStatement(
                "SELECT set_config('app.tenant_id', ?, true), set_config('app.company_id', ?, true)")) {
            statement.setString(1, TENANT);
            statement.setString(2, COMPANY);
            statement.execute();
        }
    }
}

package tech.kayys.numou.syirkah.persistence.jdbc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.kayys.numou.syirkah.application.calculation.ApplyCalculationSnapshot;
import tech.kayys.numou.syirkah.application.governance.CalculationApprovalEvidence;
import tech.kayys.numou.syirkah.application.governance.CalculationApprovalEvidenceStore;
import tech.kayys.numou.syirkah.application.governance.CalculationSnapshotStore;
import tech.kayys.numou.syirkah.application.ledger.PartnerEconomicLedgerStore;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;
import tech.kayys.numou.syirkah.domain.ledger.PartnerEconomicMovement;

import javax.sql.DataSource;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcCalculationMaterializationStoreIntegrationTest {
    private static final String TENANT = "materialization-tenant";
    private static final String COMPANY = "materialization-company";
    private static final Instant APPROVED_AT = Instant.parse("2026-12-31T10:00:00Z");
    private static final Instant REQUESTED_AT = Instant.parse("2026-12-31T11:00:00Z");

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static DataSource admin;
    private static DataSource application;

    @BeforeAll
    static void migrate() throws Exception {
        PGSimpleDataSource adminSource = new PGSimpleDataSource();
        adminSource.setURL(POSTGRES.getJdbcUrl());
        adminSource.setUser(POSTGRES.getUsername());
        adminSource.setPassword(POSTGRES.getPassword());
        admin = adminSource;
        for (String name : List.of(
                "V001__syirkah_application.sql",
                "V002__syirkah_agreement_sequence.sql",
                "V003__syirkah_outbox_delivery.sql",
                "V004__partner_economic_ledger.sql",
                "V005__governance_approval_evidence.sql",
                "V006__calculation_snapshot_store.sql")) {
            try (InputStream input = JdbcCalculationMaterializationStoreIntegrationTest.class
                    .getResourceAsStream("/db/migration/" + name)) {
                if (input == null) throw new IllegalStateException("Missing migration " + name);
                String sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                try (Connection connection = admin.getConnection();
                     Statement statement = connection.createStatement()) {
                    statement.execute(sql);
                }
            }
        }
        try (Connection connection = admin.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE ROLE syirkah_materialization_app LOGIN PASSWORD 'syirkah_materialization_app' NOSUPERUSER NOBYPASSRLS");
            statement.execute("GRANT USAGE ON SCHEMA public TO syirkah_materialization_app");
            statement.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO syirkah_materialization_app");
        }
        PGSimpleDataSource app = new PGSimpleDataSource();
        app.setURL(POSTGRES.getJdbcUrl());
        app.setUser("syirkah_materialization_app");
        app.setPassword("syirkah_materialization_app");
        application = app;
    }

    @BeforeEach
    void clearTenantFixtures() throws Exception {
        try (Connection connection = admin.getConnection(); Statement statement = connection.createStatement()) {
            statement.executeUpdate("DELETE FROM syirkah_calculation_approval_current WHERE tenant_id = '" + TENANT + "'");
            statement.executeUpdate("DELETE FROM syirkah_governance_decision_evidence WHERE tenant_id = '" + TENANT + "'");
            statement.executeUpdate("DELETE FROM syirkah_economic_command WHERE tenant_id = '" + TENANT + "'");
            statement.executeUpdate("DELETE FROM syirkah_economic_movement WHERE tenant_id = '" + TENANT + "'");
            statement.executeUpdate("DELETE FROM syirkah_outbox WHERE tenant_id = '" + TENANT + "'");
            statement.executeUpdate("DELETE FROM syirkah_economic_ledger_sequence WHERE tenant_id = '" + TENANT + "'");
        }
    }

    @Test
    void materializesApprovedSnapshotAndWritesMovementCommandAndOutboxAtomically() {
        Fixture fixture = new Fixture();
        fixture.persistSnapshot();
        fixture.recordDecision(CalculationApprovalEvidence.State.APPROVED, null);
        AtomicInteger eligibilityCalls = new AtomicInteger();
        var store = new JdbcCalculationMaterializationStore(application, (connection, app, command) -> {
            assertFalse(connection.getAutoCommit(), "eligibility must run in the ledger transaction");
            eligibilityCalls.incrementAndGet();
        });

        var receipt = store.materialize(fixture.application, fixture.command);
        assertEquals(PartnerEconomicLedgerStore.AppendStatus.APPENDED, receipt.status());
        assertEquals(1, count("syirkah_economic_movement"));
        assertEquals(1, count("syirkah_economic_command"));
        assertEquals(1, count("syirkah_outbox"));
        assertEquals(1, eligibilityCalls.get());
    }

    @Test
    void supersedingRejectionBlocksNewMaterializationButDoesNotUndoCommittedReplay() {
        Fixture fixture = new Fixture();
        fixture.persistSnapshot();
        UUID approvedDecision = fixture.recordDecision(CalculationApprovalEvidence.State.APPROVED, null);
        var store = new JdbcCalculationMaterializationStore(application, (connection, app, command) -> { });

        var first = store.materialize(fixture.application, fixture.command);
        fixture.recordDecision(CalculationApprovalEvidence.State.REJECTED, approvedDecision);

        var replay = store.materialize(fixture.application, fixture.command);
        assertEquals(PartnerEconomicLedgerStore.AppendStatus.ALREADY_APPENDED, replay.status());
        assertEquals(first.eventId(), replay.eventId());

        Fixture unmaterialized = new Fixture("calc-rejected", "agreement-rejected");
        unmaterialized.persistSnapshot();
        unmaterialized.recordDecision(CalculationApprovalEvidence.State.REJECTED, null);
        assertThrows(JdbcCalculationMaterializationStore.MaterializationNotApprovedException.class,
                () -> store.materialize(unmaterialized.application, unmaterialized.command));
        assertEquals(1, count("syirkah_economic_movement"));
        assertEquals(1, count("syirkah_outbox"));
    }

    @Test
    void agreementEligibilityFailureRollsBackMovementSequenceIdempotencyAndOutbox() {
        Fixture fixture = new Fixture();
        fixture.persistSnapshot();
        fixture.recordDecision(CalculationApprovalEvidence.State.APPROVED, null);
        var store = new JdbcCalculationMaterializationStore(application, (connection, app, command) -> {
            assertFalse(connection.getAutoCommit());
            throw new IllegalStateException("agreement revision or party is not eligible");
        });

        assertThrows(IllegalStateException.class, () -> store.materialize(fixture.application, fixture.command));
        assertEquals(0, count("syirkah_economic_movement"));
        assertEquals(0, count("syirkah_economic_command"));
        assertEquals(0, count("syirkah_economic_ledger_sequence"));
        assertEquals(0, count("syirkah_outbox"));
    }

    @Test
    void rejectsForgedMovementAmountBeforeOpeningTransaction() {
        Fixture fixture = new Fixture();
        fixture.persistSnapshot();
        fixture.recordDecision(CalculationApprovalEvidence.State.APPROVED, null);
        var original = fixture.command;
        var movement = original.movements().get(0);
        var forged = new PartnerEconomicMovement(movement.movementId(), movement.tenantId(),
                movement.companyId(), movement.agreementId(), movement.agreementRevision(),
                movement.partyId(), movement.type(), null, new BigDecimal("99.00"),
                movement.currencyCode(), movement.currencyScale(), movement.sourceReference(),
                movement.sourceContentHash(), movement.evidenceReference(),
                movement.aggregateSequence(), movement.occurredAt());
        var forgedCommand = new PartnerEconomicLedgerStore.AppendCommand(
                original.tenantId(), original.companyId(), original.agreementId(), original.currencyCode(),
                original.currencyScale(), original.expectedLastSequence(), original.idempotencyKey(),
                original.requestFingerprint(), original.eventId(), original.occurredAt(),
                original.correlationId(), original.causationId(), List.of(forged));
        var store = new JdbcCalculationMaterializationStore(application, (connection, app, command) -> { });

        assertThrows(JdbcCalculationMaterializationStore.MaterializationConflictException.class,
                () -> store.materialize(fixture.application, forgedCommand));
        assertEquals(0, count("syirkah_economic_movement"));
        assertEquals(0, count("syirkah_outbox"));
    }


    @Test
    void concurrentRetriesMaterializeExactlyOnceAndReturnTheCanonicalReceipt() throws Exception {
        Fixture fixture = new Fixture();
        fixture.persistSnapshot();
        fixture.recordDecision(CalculationApprovalEvidence.State.APPROVED, null);

        CountDownLatch workersReady = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch firstInsideEligibility = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        AtomicInteger eligibilityCalls = new AtomicInteger();
        var store = new JdbcCalculationMaterializationStore(application, (connection, app, command) -> {
            assertFalse(connection.getAutoCommit());
            if (eligibilityCalls.incrementAndGet() == 1) {
                firstInsideEligibility.countDown();
                try {
                    if (!releaseFirst.await(10, TimeUnit.SECONDS))
                        throw new IllegalStateException("timed out waiting to release first materialization");
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("materialization test interrupted", interrupted);
                }
            }
        });

        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<PartnerEconomicLedgerStore.AppendReceipt> first = executor.submit(() -> {
                workersReady.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("start gate timed out");
                return store.materialize(fixture.application, fixture.command);
            });
            Future<PartnerEconomicLedgerStore.AppendReceipt> second = executor.submit(() -> {
                workersReady.countDown();
                if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("start gate timed out");
                return store.materialize(fixture.application, fixture.command);
            });

            assertTrue(workersReady.await(10, TimeUnit.SECONDS), "both workers must be ready");
            start.countDown();
            assertTrue(firstInsideEligibility.await(10, TimeUnit.SECONDS),
                    "one transaction must reach the eligibility boundary");
            releaseFirst.countDown();

            var firstReceipt = first.get(20, TimeUnit.SECONDS);
            var secondReceipt = second.get(20, TimeUnit.SECONDS);
            assertEquals(firstReceipt.eventId(), secondReceipt.eventId());
            assertEquals(1, List.of(firstReceipt, secondReceipt).stream()
                    .filter(receipt -> receipt.status() == PartnerEconomicLedgerStore.AppendStatus.APPENDED).count());
            assertEquals(1, List.of(firstReceipt, secondReceipt).stream()
                    .filter(receipt -> receipt.status() == PartnerEconomicLedgerStore.AppendStatus.ALREADY_APPENDED).count());
            assertEquals(1, eligibilityCalls.get());
            assertEquals(1, count("syirkah_economic_movement"));
            assertEquals(1, count("syirkah_economic_command"));
            assertEquals(1, count("syirkah_economic_ledger_sequence"));
            assertEquals(1, count("syirkah_outbox"));
        } finally {
            releaseFirst.countDown();
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));
        }
    }

    private static long count(String table) {
        try (Connection connection = admin.getConnection(); Statement statement = connection.createStatement();
             var rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
            rows.next();
            return rows.getLong(1);
        } catch (Exception failure) {
            throw new IllegalStateException("Unable to count " + table, failure);
        }
    }

    private static final class Fixture {
        final CalculationSnapshot snapshot;
        final UUID approvalId = UUID.randomUUID();
        final ApplyCalculationSnapshot application;
        final PartnerEconomicLedgerStore.AppendCommand command;

        Fixture() { this("calc-materialize", "agreement-materialize"); }

        Fixture(String calculationId, String agreementId) {
            snapshot = CalculationSnapshot.create(
                    TENANT, COMPANY, calculationId, agreementId, 2, "close-" + calculationId,
                    LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-31"),
                    Instant.parse("2026-12-31T09:00:00Z"), "nisbah-allocation", "1.0",
                    "sharia-standard", "2026.1", "IDR", 2, new BigDecimal("100.00"),
                    CalculationSnapshot.ResultType.PROFIT, CalculationSnapshot.LossClassification.NONE,
                    List.of(new CalculationSnapshot.AllocationLine(
                            "partner-a", new BigDecimal("100.00"), "NISBAH", "100/100")),
                    List.of("close-evidence:" + calculationId));
            var approval = new ApplyCalculationSnapshot.Approval(approvalId.toString(),
                    ApplyCalculationSnapshot.ApprovalState.APPROVED, "governance-reviewer",
                    APPROVED_AT, snapshot.contentHash(), snapshot.shariaPolicyId(), snapshot.shariaPolicyVersion());
            application = new ApplyCalculationSnapshot(TENANT, COMPANY, "syirkah-operator", snapshot,
                    approval, "materialize:" + calculationId + ":" + snapshot.contentHash(),
                    REQUESTED_AT, "correlation-" + calculationId, "causation-" + calculationId);
            command = appendCommand();
        }

        void persistSnapshot() {
            assertEquals(CalculationSnapshotStore.StoreResult.STORED,
                    new JdbcCalculationSnapshotStore(applicationDataSource()).store(snapshot));
        }

        UUID recordDecision(CalculationApprovalEvidence.State state, UUID supersedes) {
            UUID decisionId = supersedes == null ? approvalId : UUID.randomUUID();
            UUID eventId = UUID.nameUUIDFromBytes(
                    ("numou-governance:decision-recorded:" + decisionId).getBytes(StandardCharsets.UTF_8));
            var evidence = new CalculationApprovalEvidence(eventId, decisionId, TENANT, COMPANY,
                    snapshot.calculationId(), snapshot.contentHash(), snapshot.agreementId(),
                    snapshot.agreementRevision(), snapshot.shariaPolicyId(), snapshot.shariaPolicyVersion(),
                    state, "governance-reviewer", APPROVED_AT, supersedes == null ? 1 : 2,
                    supersedes, sha256("event-content:" + decisionId), APPROVED_AT.plusSeconds(1));
            new JdbcCalculationApprovalEvidenceStore(applicationDataSource()).apply(evidence);
            return decisionId;
        }

        PartnerEconomicLedgerStore.AppendCommand appendCommand() {
            String approval = approvalId.toString();
            String source = "calculation:" + snapshot.calculationId() + ":approval:" + approval;
            String evidence = "syirkah-calculation://" + snapshot.calculationId() + "/" + snapshot.contentHash();
            var allocation = snapshot.allocations().get(0);
            var movement = new PartnerEconomicMovement(
                    "syirkah-movement-" + digest("movement", snapshot.contentHash(), approval,
                            "PROFIT_ENTITLEMENT", allocation.partyId()),
                    TENANT, COMPANY, snapshot.agreementId(), snapshot.agreementRevision(), allocation.partyId(),
                    PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT, null, allocation.amount(),
                    snapshot.currencyCode(), snapshot.currencyScale(), source, snapshot.contentHash(),
                    evidence, 1, REQUESTED_AT);
            String fingerprint = digest("append-calculation:v1", TENANT, COMPANY, snapshot.calculationId(),
                    snapshot.contentHash(), approval, "0");
            String eventId = "syirkah-ledger-event-" + digest("event", snapshot.contentHash(), approval);
            return new PartnerEconomicLedgerStore.AppendCommand(TENANT, COMPANY, snapshot.agreementId(),
                    snapshot.currencyCode(), snapshot.currencyScale(), 0, application.idempotencyKey(),
                    fingerprint, eventId, REQUESTED_AT, application.correlationId(),
                    application.causationId(), List.of(movement));
        }
    }

    private static DataSource applicationDataSource() { return application; }

    private static String digest(String... fields) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String field : fields) {
                byte[] bytes = field.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}

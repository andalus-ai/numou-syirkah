package tech.kayys.numou.syirkah.persistence.jdbc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.postgresql.ds.PGSimpleDataSource;
import tech.kayys.numou.syirkah.application.calculation.ApplyCalculationSnapshot;
import tech.kayys.numou.syirkah.application.calculation.ApplyCalculationSnapshotService;
import tech.kayys.numou.syirkah.application.calculation.CalculationApplicationPort;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;
import tech.kayys.numou.syirkah.application.outbox.OutboxDispatchPort;
import java.time.Duration;

import javax.sql.DataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcTransactionPortIntegrationTest {
    private static final String TENANT = "tenant-it";
    private static final String COMPANY = "company-it";
    private static final Instant REQUESTED_AT = Instant.parse("2026-02-03T00:00:00Z");

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine");

    private static DataSource adminDataSource;
    private static DataSource dataSource;
    private JdbcTransactionPort transactions;

    @BeforeAll
    static void createSchema() throws Exception {
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setURL(POSTGRES.getJdbcUrl());
        source.setUser(POSTGRES.getUsername());
        source.setPassword(POSTGRES.getPassword());
        adminDataSource = source;

        executeMigration("db/migration/V001__syirkah_application.sql");
        executeMigration("db/migration/V002__syirkah_agreement_sequence.sql");
        executeMigration("db/migration/V003__syirkah_outbox_delivery.sql");
        for (String table : List.of("syirkah_application", "syirkah_partner_movement",
                "syirkah_idempotency", "syirkah_outbox", "syirkah_agreement_sequence", "syirkah_inbox", "syirkah_outbox_replay")) {
            execute("ALTER TABLE " + table + " FORCE ROW LEVEL SECURITY");
        }
        execute("""
                CREATE TABLE test_syirkah_agreement (
                    tenant_id varchar(128) NOT NULL,
                    company_id varchar(128) NOT NULL,
                    agreement_id varchar(128) NOT NULL,
                    active boolean NOT NULL,
                    revision integer NOT NULL,
                    policy_id varchar(128) NOT NULL,
                    policy_version varchar(128) NOT NULL,
                    PRIMARY KEY (tenant_id, company_id, agreement_id)
                );
                CREATE TABLE test_syirkah_agreement_party (
                    tenant_id varchar(128) NOT NULL,
                    company_id varchar(128) NOT NULL,
                    agreement_id varchar(128) NOT NULL,
                    party_id varchar(128) NOT NULL,
                    PRIMARY KEY (tenant_id, company_id, agreement_id, party_id)
                );
                CREATE TABLE test_syirkah_approval (
                    tenant_id varchar(128) NOT NULL,
                    company_id varchar(128) NOT NULL,
                    approval_id varchar(128) NOT NULL,
                    state varchar(32) NOT NULL,
                    approved_by varchar(128) NOT NULL,
                    approved_at timestamptz NOT NULL,
                    calculation_hash char(64) NOT NULL,
                    policy_id varchar(128) NOT NULL,
                    policy_version varchar(128) NOT NULL,
                    authorized_reviewer boolean NOT NULL,
                    withdrawn_or_expired_at timestamptz,
                    PRIMARY KEY (tenant_id, company_id, approval_id)
                );
                CREATE TABLE test_inbox_effect (
                    tenant_id varchar(128) NOT NULL,
                    company_id varchar(128) NOT NULL,
                    event_id varchar(128) NOT NULL,
                    PRIMARY KEY (tenant_id, company_id, event_id)
                );
                """);
        forceTenantRls("test_syirkah_agreement");
        forceTenantRls("test_syirkah_agreement_party");
        forceTenantRls("test_syirkah_approval");
        forceTenantRls("test_inbox_effect");

        // Exercise RLS as a real application role: PostgreSQL superusers bypass RLS,
        // even when FORCE ROW LEVEL SECURITY is enabled on the tables.
        execute("CREATE ROLE syirkah_app LOGIN PASSWORD 'syirkah_app' NOSUPERUSER NOBYPASSRLS");
        execute("GRANT USAGE ON SCHEMA public TO syirkah_app");
        execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO syirkah_app");
        PGSimpleDataSource applicationSource = new PGSimpleDataSource();
        applicationSource.setURL(POSTGRES.getJdbcUrl());
        applicationSource.setUser("syirkah_app");
        applicationSource.setPassword("syirkah_app");
        dataSource = applicationSource;
        seedEvidence();
    }

    @BeforeEach
    void setUp() {
        transactions = new JdbcTransactionPort(dataSource, Clock.systemUTC(), new TestEvidenceReader());
        clearApplicationData();
    }

    @Test
    void concurrentSameKeyAndSameRequestProducesOneApplicationAndOneReplay() throws Exception {
        var service = service();
        var command = command(snapshot(), "same-key");
        var ready = new CountDownLatch(2);
        var start = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> applyAfterBarrier(service, command, ready, start));
            var second = executor.submit(() -> applyAfterBarrier(service, command, ready, start));
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();

            var resultA = first.get(20, TimeUnit.SECONDS);
            var resultB = second.get(20, TimeUnit.SECONDS);
            assertEquals(1, List.of(resultA, resultB).stream()
                    .filter(CalculationApplicationPort.Applied.class::isInstance).count());
            assertEquals(1, List.of(resultA, resultB).stream()
                    .filter(CalculationApplicationPort.AlreadyApplied.class::isInstance).count());
        }

        assertEquals(1, count("syirkah_application"));
        assertEquals(2, count("syirkah_partner_movement"));
        assertEquals(1, count("syirkah_idempotency"));
        assertEquals(1, count("syirkah_outbox"));
    }

    @Test
    void differentRequestUsingSameKeyReturnsConflictWithoutAdditionalWrites() {
        var service = service();
        var first = service.apply(command(snapshot(), "reused-key"));
        var different = service.apply(command(snapshot("calculation-2"), "reused-key"));

        assertInstanceOf(CalculationApplicationPort.Applied.class, first);
        assertInstanceOf(CalculationApplicationPort.Conflict.class, different);
        assertEquals(1, count("syirkah_application"));
        assertEquals(2, count("syirkah_partner_movement"));
        assertEquals(1, count("syirkah_outbox"));
    }

    @Test
    void rollbackRemovesMovementAndSequenceWritesTogether() {
        var calculation = snapshot();
        assertThrows(IllegalStateException.class, () -> transactions.inTransaction(work -> {
            work.setTenantScope(TENANT, COMPANY);
            work.lockIdempotencyKey(TENANT, COMPANY, "rollback-key");
            work.appendPartnerMovements("missing-application", calculation, "actor-it", REQUESTED_AT);
            throw new IllegalStateException("force rollback");
        }));

        assertEquals(0, count("syirkah_partner_movement"));
        assertEquals(0, count("syirkah_agreement_sequence"));
    }

    @Test
    void rowLevelSecurityHidesOtherTenantAndCompanyRows() throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection, "tenant-other", COMPANY);
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT count(*) FROM test_syirkah_agreement")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1));
            }
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT count(*) FROM syirkah_application")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getInt(1));
            }
            connection.rollback();
        }
    }


    @Test
    void competingWorkersDoNotDoubleClaimAndExpiredLeaseFencesOldWorker() throws InterruptedException {
        service().apply(command(snapshot(), "outbox-claim"));
        var dispatcher = new JdbcOutboxDispatchPort(dataSource);
        var first = dispatcher.claim(new OutboxDispatchPort.ClaimRequest(
                TENANT, COMPANY, "worker-a", 10, Duration.ofSeconds(1)));
        assertEquals(1, first.size());

        var competing = dispatcher.claim(new OutboxDispatchPort.ClaimRequest(
                TENANT, COMPANY, "worker-b", 10, Duration.ofSeconds(1)));
        assertTrue(competing.isEmpty());

        Thread.sleep(1100);
        var reclaimed = dispatcher.claim(new OutboxDispatchPort.ClaimRequest(
                TENANT, COMPANY, "worker-b", 10, Duration.ofSeconds(1)));
        assertEquals(1, reclaimed.size());
        assertNotEquals(first.getFirst().leaseToken(), reclaimed.getFirst().leaseToken());
        assertFalse(dispatcher.markPublished(TENANT, COMPANY, first.getFirst().eventId(),
                first.getFirst().leaseToken(), Instant.now()));
        assertTrue(dispatcher.markPublished(TENANT, COMPANY, reclaimed.getFirst().eventId(),
                reclaimed.getFirst().leaseToken(), Instant.now()));
    }

    @Test
    void failedDeliveryRetriesThenMovesToDeadLetter() {
        service().apply(command(snapshot(), "outbox-retry"));
        var dispatcher = new JdbcOutboxDispatchPort(dataSource);
        var first = dispatcher.claim(new OutboxDispatchPort.ClaimRequest(
                TENANT, COMPANY, "worker-a", 1, Duration.ofMinutes(1))).getFirst();
        assertEquals(1, first.attempt());
        assertEquals(OutboxDispatchPort.FailureDisposition.RETRY_SCHEDULED,
                dispatcher.markFailed(TENANT, COMPANY, first.eventId(), first.leaseToken(),
                        "temporary broker outage", Instant.now().minusSeconds(1), 2));

        var second = dispatcher.claim(new OutboxDispatchPort.ClaimRequest(
                TENANT, COMPANY, "worker-a", 1, Duration.ofMinutes(1))).getFirst();
        assertEquals(2, second.attempt());
        assertEquals(OutboxDispatchPort.FailureDisposition.DEAD_LETTERED,
                dispatcher.markFailed(TENANT, COMPANY, second.eventId(), second.leaseToken(),
                        "permanent broker failure", Instant.now(), 2));
        assertTrue(dispatcher.claim(new OutboxDispatchPort.ClaimRequest(
                TENANT, COMPANY, "worker-a", 1, Duration.ofMinutes(1))).isEmpty());
        assertEquals(1, countWhere("syirkah_outbox", "delivery_state = 'DEAD'"));
        assertTrue(dispatcher.replayDeadLetter(TENANT, COMPANY, second.eventId(),
                "operator-it", "broker credentials rotated", Instant.EPOCH));
        assertFalse(dispatcher.replayDeadLetter(TENANT, COMPANY, second.eventId(),
                "operator-it", "duplicate replay request", Instant.EPOCH));
        assertEquals(1, count("syirkah_outbox_replay"));
        var replayed = dispatcher.claim(new OutboxDispatchPort.ClaimRequest(
                TENANT, COMPANY, "worker-a", 1, Duration.ofMinutes(1))).getFirst();
        assertEquals(1, replayed.attempt());
        assertTrue(dispatcher.markPublished(TENANT, COMPANY, replayed.eventId(),
                replayed.leaseToken(), Instant.now()));
    }

    @Test
    void inboxDeduplicatesAndRollsBackDeduplicationWhenHandlerFails() {
        var inbox = new JdbcInboxPort(dataSource);
        assertThrows(IllegalStateException.class, () ->
                inbox.processOnce(TENANT, COMPANY, "test-consumer", "event-inbox",
                        connection -> { throw new IllegalStateException("handler failed"); }));
        assertTrue(inbox.processOnce(TENANT, COMPANY, "test-consumer", "event-inbox", connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO test_inbox_effect (tenant_id, company_id, event_id) VALUES (?, ?, ?)")) {
                statement.setString(1, TENANT);
                statement.setString(2, COMPANY);
                statement.setString(3, "event-inbox");
                statement.executeUpdate();
            }
        }));
        assertFalse(inbox.processOnce(TENANT, COMPANY, "test-consumer", "event-inbox", connection -> fail("duplicate must not invoke handler")));
        assertEquals(1, count("syirkah_inbox"));
        assertEquals(1, count("test_inbox_effect"));
    }

    private static CalculationApplicationPort.ApplyCalculationResult applyAfterBarrier(
            ApplyCalculationSnapshotService service, ApplyCalculationSnapshot command,
            CountDownLatch ready, CountDownLatch start) throws InterruptedException {
        ready.countDown();
        if (!start.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("start barrier timed out");
        return service.apply(command);
    }

    private ApplyCalculationSnapshotService service() {
        AtomicInteger ids = new AtomicInteger();
        return new ApplyCalculationSnapshotService(
                () -> new ApplyCalculationSnapshotService.ExecutionContext(TENANT, COMPANY, "actor-it"),
                transactions,
                () -> "application-it-" + ids.incrementAndGet());
    }

    private static ApplyCalculationSnapshot command(CalculationSnapshot calculation, String key) {
        var approval = new ApplyCalculationSnapshot.Approval(
                "approval-it", ApplyCalculationSnapshot.ApprovalState.APPROVED, "reviewer-it",
                Instant.parse("2026-02-02T00:00:00Z"), calculation.contentHash(), "policy-it", "v1");
        return new ApplyCalculationSnapshot(TENANT, COMPANY, "actor-it", calculation, approval,
                key, REQUESTED_AT, "correlation-it", "causation-it");
    }

    private static CalculationSnapshot snapshot() {
        return snapshot("calculation-it");
    }

    private static CalculationSnapshot snapshot(String calculationId) {
        return CalculationSnapshot.create(TENANT, COMPANY, calculationId, "agreement-it", 1, "closing-it",
                LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"),
                Instant.parse("2026-02-01T00:00:00Z"), "algorithm-it", "1", "policy-it", "v1",
                "IDR", 0, new BigDecimal("100"), CalculationSnapshot.ResultType.PROFIT,
                CalculationSnapshot.LossClassification.NONE,
                List.of(new CalculationSnapshot.AllocationLine("party-a", new BigDecimal("60"), "nisbah", "0.6"),
                        new CalculationSnapshot.AllocationLine("party-b", new BigDecimal("40"), "nisbah", "0.4")),
                List.of("closing-evidence"));
    }

    private static final class TestEvidenceReader implements JdbcTransactionPort.TransactionalEvidenceReader {
        @Override
        public ApplyCalculationSnapshotService.AgreementState findAgreementForUpdate(
                Connection connection, String tenant, String company, String agreementId) throws SQLException {
            String sql = """
                    SELECT active, revision, policy_id, policy_version
                    FROM test_syirkah_agreement
                    WHERE tenant_id = ? AND company_id = ? AND agreement_id = ?
                    FOR UPDATE
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, tenant);
                statement.setString(2, company);
                statement.setString(3, agreementId);
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) throw new SQLException("agreement not found");
                    Set<String> parties = new java.util.HashSet<>();
                    try (PreparedStatement participants = connection.prepareStatement("""
                            SELECT party_id FROM test_syirkah_agreement_party
                            WHERE tenant_id = ? AND company_id = ? AND agreement_id = ?
                            """)) {
                        participants.setString(1, tenant);
                        participants.setString(2, company);
                        participants.setString(3, agreementId);
                        try (ResultSet partyRows = participants.executeQuery()) {
                            while (partyRows.next()) parties.add(partyRows.getString(1));
                        }
                    }
                    return new ApplyCalculationSnapshotService.AgreementState(
                            rows.getBoolean(1), rows.getInt(2), rows.getString(3), rows.getString(4), parties);
                }
            }
        }

        @Override
        public ApplyCalculationSnapshotService.ApprovalEvidence findApprovalForUpdate(
                Connection connection, String tenant, String company, String approvalId) throws SQLException {
            String sql = """
                    SELECT state, approved_by, approved_at, calculation_hash, policy_id,
                           policy_version, authorized_reviewer, withdrawn_or_expired_at
                    FROM test_syirkah_approval
                    WHERE tenant_id = ? AND company_id = ? AND approval_id = ?
                    FOR UPDATE
                    """;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, tenant);
                statement.setString(2, company);
                statement.setString(3, approvalId);
                try (ResultSet rows = statement.executeQuery()) {
                    if (!rows.next()) throw new SQLException("approval not found");
                    var withdrawn = rows.getTimestamp(8);
                    return new ApplyCalculationSnapshotService.ApprovalEvidence(
                            ApplyCalculationSnapshot.ApprovalState.valueOf(rows.getString(1)),
                            rows.getString(2), rows.getTimestamp(3).toInstant(), rows.getString(4),
                            rows.getString(5), rows.getString(6), rows.getBoolean(7),
                            withdrawn == null ? null : withdrawn.toInstant());
                }
            }
        }
    }

    private static void executeMigration(String resource) throws IOException, SQLException {
        try (var input = JdbcTransactionPortIntegrationTest.class.getClassLoader().getResourceAsStream(resource)) {
            if (input == null) throw new IOException("Missing migration " + resource);
            String sql = new String(input.readAllBytes(), StandardCharsets.UTF_8)
                    .replaceAll("(?m)^\\s*--.*$", "");
            for (String statement : sql.split(";")) {
                if (!statement.isBlank()) execute(statement);
            }
        }
    }

    private static void execute(String sql) throws SQLException {
        try (Connection connection = adminDataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static void forceTenantRls(String table) throws SQLException {
        execute("ALTER TABLE " + table + " ENABLE ROW LEVEL SECURITY");
        execute("ALTER TABLE " + table + " FORCE ROW LEVEL SECURITY");
        execute("CREATE POLICY " + table + "_scope ON " + table
                + " USING (tenant_id = current_setting('app.tenant_id', true)"
                + " AND company_id = current_setting('app.company_id', true))"
                + " WITH CHECK (tenant_id = current_setting('app.tenant_id', true)"
                + " AND company_id = current_setting('app.company_id', true))");
    }

    private static void seedEvidence() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection, TENANT, COMPANY);
            try (PreparedStatement agreement = connection.prepareStatement("""
                    INSERT INTO test_syirkah_agreement
                    (tenant_id, company_id, agreement_id, active, revision, policy_id, policy_version)
                    VALUES (?, ?, 'agreement-it', true, 1, 'policy-it', 'v1')
                    """)) {
                agreement.setString(1, TENANT);
                agreement.setString(2, COMPANY);
                agreement.executeUpdate();
            }
            try (PreparedStatement party = connection.prepareStatement("""
                    INSERT INTO test_syirkah_agreement_party
                    (tenant_id, company_id, agreement_id, party_id)
                    VALUES (?, ?, 'agreement-it', ?)
                    """)) {
                for (String partyId : List.of("party-a", "party-b")) {
                    party.setString(1, TENANT);
                    party.setString(2, COMPANY);
                    party.setString(3, partyId);
                    party.addBatch();
                }
                party.executeBatch();
            }
            try (PreparedStatement approval = connection.prepareStatement("""
                    INSERT INTO test_syirkah_approval
                    (tenant_id, company_id, approval_id, state, approved_by, approved_at,
                     calculation_hash, policy_id, policy_version, authorized_reviewer)
                    VALUES (?, ?, 'approval-it', 'APPROVED', 'reviewer-it', ?,
                            ?, 'policy-it', 'v1', true)
                    """)) {
                approval.setString(1, TENANT);
                approval.setString(2, COMPANY);
                approval.setTimestamp(3, java.sql.Timestamp.from(Instant.parse("2026-02-02T00:00:00Z")));
                approval.setString(4, snapshot().contentHash());
                approval.executeUpdate();
            }
            connection.commit();
        }
    }

    private void clearApplicationData() {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection, TENANT, COMPANY);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM syirkah_inbox");
                statement.executeUpdate("DELETE FROM syirkah_outbox_replay");
                statement.executeUpdate("DELETE FROM test_inbox_effect");
                statement.executeUpdate("DELETE FROM syirkah_outbox");
                statement.executeUpdate("DELETE FROM syirkah_idempotency");
                statement.executeUpdate("DELETE FROM syirkah_partner_movement");
                statement.executeUpdate("DELETE FROM syirkah_application");
                statement.executeUpdate("DELETE FROM syirkah_agreement_sequence");
            }
            connection.commit();
        } catch (SQLException failure) {
            throw new IllegalStateException("Unable to clear integration fixture", failure);
        }
    }

    private static long countWhere(String table, String predicate) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection, TENANT, COMPANY);
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT count(*) FROM " + table + " WHERE " + predicate)) {
                rows.next();
                long count = rows.getLong(1);
                connection.commit();
                return count;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Unable to count " + table, failure);
        }
    }

    private static long count(String table) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection, TENANT, COMPANY);
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
                rows.next();
                long count = rows.getLong(1);
                connection.commit();
                return count;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Unable to count " + table, failure);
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
}

package tech.kayys.numou.syirkah.persistence.jdbc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.kayys.numou.syirkah.application.governance.CalculationApprovalEvidence;
import tech.kayys.numou.syirkah.application.governance.CalculationApprovalEvidenceStore;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcCalculationApprovalEvidenceStoreIntegrationTest {
    private static final String TENANT = "approval-tenant";
    private static final String COMPANY = "approval-company";
    private static final String CALCULATION = "approval-calculation";
    private static final Instant NOW = Instant.parse("2026-12-30T00:00:00Z");

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static DataSource admin;
    private static DataSource application;
    private JdbcCalculationApprovalEvidenceStore store;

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
                "db/migration/V005__governance_approval_evidence.sql")) {
            executeMigration(migration);
        }
        execute("CREATE ROLE syirkah_approval_app LOGIN PASSWORD 'syirkah_approval_app' NOSUPERUSER NOBYPASSRLS");
        execute("GRANT USAGE ON SCHEMA public TO syirkah_approval_app");
        execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO syirkah_approval_app");

        PGSimpleDataSource appSource = new PGSimpleDataSource();
        appSource.setURL(POSTGRES.getJdbcUrl());
        appSource.setUser("syirkah_approval_app");
        appSource.setPassword("syirkah_approval_app");
        application = appSource;
    }

    @BeforeEach
    void setUp() throws SQLException {
        store = new JdbcCalculationApprovalEvidenceStore(application);
        try (Connection connection = application.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM syirkah_calculation_approval_current");
                statement.executeUpdate("DELETE FROM syirkah_governance_decision_evidence");
            }
            connection.commit();
        }
    }

    @Test
    void appliesDecisionAndDeduplicatesSameEventAtomically() {
        var evidence = evidence(UUID.randomUUID(), UUID.randomUUID(), null,
                CalculationApprovalEvidence.State.APPROVED, "a".repeat(64));

        assertEquals(CalculationApprovalEvidenceStore.ApplyResult.APPLIED, store.apply(evidence));
        assertEquals(CalculationApprovalEvidenceStore.ApplyResult.DUPLICATE, store.apply(evidence));
        var current = store.findCurrent(TENANT, COMPANY, CALCULATION).orElseThrow();
        assertEquals(evidence.decisionId(), current.decisionId());
        assertEquals(CalculationApprovalEvidence.State.APPROVED, current.state());
        assertEquals(1, count("syirkah_governance_decision_evidence"));
        assertEquals(1, count("syirkah_calculation_approval_current"));
    }

    @Test
    void rejectionMustSupersedeAndReplacesTheCurrentApprovalHead() {
        UUID approvalDecision = UUID.randomUUID();
        store.apply(evidence(UUID.randomUUID(), approvalDecision, null,
                CalculationApprovalEvidence.State.APPROVED, "b".repeat(64)));
        var rejection = evidence(UUID.randomUUID(), UUID.randomUUID(), approvalDecision,
                CalculationApprovalEvidence.State.REJECTED, "c".repeat(64));

        store.apply(rejection);

        var current = store.findCurrent(TENANT, COMPANY, CALCULATION).orElseThrow();
        assertEquals(rejection.decisionId(), current.decisionId());
        assertEquals(CalculationApprovalEvidence.State.REJECTED, current.state());
        assertEquals(2, count("syirkah_governance_decision_evidence"));
    }

    @Test
    void refusesUnlinkedReplacementAndLeavesCurrentEvidenceUntouched() {
        var first = evidence(UUID.randomUUID(), UUID.randomUUID(), null,
                CalculationApprovalEvidence.State.APPROVED, "d".repeat(64));
        store.apply(first);
        var unrelated = evidence(UUID.randomUUID(), UUID.randomUUID(), null,
                CalculationApprovalEvidence.State.REJECTED, "e".repeat(64));

        assertThrows(JdbcCalculationApprovalEvidenceStore.SupersessionConflictException.class,
                () -> store.apply(unrelated));
        assertEquals(first.decisionId(),
                store.findCurrent(TENANT, COMPANY, CALCULATION).orElseThrow().decisionId());
        assertEquals(1, count("syirkah_governance_decision_evidence"));
    }

    @Test
    void refusesReusedEventIdWithDifferentPayloadHash() {
        var first = evidence(UUID.randomUUID(), UUID.randomUUID(), null,
                CalculationApprovalEvidence.State.APPROVED, "f".repeat(64));
        store.apply(first);
        var conflicting = new CalculationApprovalEvidence(first.eventId(), UUID.randomUUID(),
                TENANT, COMPANY, CALCULATION, first.calculationHash(), first.agreementId(),
                first.agreementRevision(), first.shariaPolicyId(), first.shariaPolicyVersion(),
                CalculationApprovalEvidence.State.APPROVED, first.decidedBy(), first.decidedAt(),
                1, null, "1".repeat(64), NOW);

        assertThrows(JdbcCalculationApprovalEvidenceStore.EventIdentityConflictException.class,
                () -> store.apply(conflicting));
    }

    @Test
    void tenantRlsHidesApprovalEvidenceWithoutScope() throws SQLException {
        store.apply(evidence(UUID.randomUUID(), UUID.randomUUID(), null,
                CalculationApprovalEvidence.State.APPROVED, "9".repeat(64)));
        try (Connection connection = application.getConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT count(*) FROM syirkah_governance_decision_evidence")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getLong(1));
            }
            connection.rollback();
        }
    }

    private static CalculationApprovalEvidence evidence(UUID eventId, UUID decisionId,
            UUID supersedes, CalculationApprovalEvidence.State state, String eventHash) {
        return new CalculationApprovalEvidence(eventId, decisionId, TENANT, COMPANY, CALCULATION,
                "1".repeat(64), "agreement-a", 2, "policy-a", "v2", state,
                "governance-reviewer", NOW, 1, supersedes, eventHash, NOW);
    }

    private static void executeMigration(String resource) throws Exception {
        try (var input = JdbcCalculationApprovalEvidenceStoreIntegrationTest.class
                .getClassLoader().getResourceAsStream(resource)) {
            if (input == null) throw new IllegalStateException("Missing migration " + resource);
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
        try (Connection connection = application.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection);
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
                rows.next();
                long result = rows.getLong(1);
                connection.commit();
                return result;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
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

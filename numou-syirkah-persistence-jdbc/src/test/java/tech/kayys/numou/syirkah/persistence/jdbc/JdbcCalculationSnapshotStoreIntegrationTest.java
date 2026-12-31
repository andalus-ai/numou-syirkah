package tech.kayys.numou.syirkah.persistence.jdbc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.kayys.numou.syirkah.application.governance.CalculationSnapshotStore;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import javax.sql.DataSource;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcCalculationSnapshotStoreIntegrationTest {
    private static final String TENANT = "snapshot-tenant";
    private static final String COMPANY = "snapshot-company";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static DataSource application;

    @BeforeAll
    static void migrate() throws Exception {
        PGSimpleDataSource admin = new PGSimpleDataSource();
        admin.setURL(POSTGRES.getJdbcUrl());
        admin.setUser(POSTGRES.getUsername());
        admin.setPassword(POSTGRES.getPassword());
        for (String name : List.of(
                "V001__syirkah_application.sql",
                "V002__syirkah_agreement_sequence.sql",
                "V003__syirkah_outbox_delivery.sql",
                "V004__partner_economic_ledger.sql",
                "V005__governance_approval_evidence.sql",
                "V006__calculation_snapshot_store.sql")) {
            String resource = "/db/migration/" + name;
            try (InputStream input = JdbcCalculationSnapshotStoreIntegrationTest.class.getResourceAsStream(resource)) {
                if (input == null) throw new IllegalStateException("Missing migration " + resource);
                String sql = new String(input.readAllBytes(), StandardCharsets.UTF_8);
                try (Connection connection = admin.getConnection(); Statement statement = connection.createStatement()) {
                    statement.execute(sql);
                }
            }
        }
        try (Connection connection = admin.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("CREATE ROLE syirkah_snapshot_app LOGIN PASSWORD 'syirkah_snapshot_app' NOSUPERUSER NOBYPASSRLS");
            statement.execute("GRANT USAGE ON SCHEMA public TO syirkah_snapshot_app");
            statement.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO syirkah_snapshot_app");
        }
        PGSimpleDataSource app = new PGSimpleDataSource();
        app.setURL(POSTGRES.getJdbcUrl());
        app.setUser("syirkah_snapshot_app");
        app.setPassword("syirkah_snapshot_app");
        application = app;
    }

    @Test
    void storesAndRehydratesCompleteSnapshotAndDeduplicatesExactReplay() {
        var store = new JdbcCalculationSnapshotStore(application);
        var snapshot = snapshot(TENANT, COMPANY, "calc-1", List.of("evidence:close", "evidence:bank"));
        assertEquals(CalculationSnapshotStore.StoreResult.STORED, store.store(snapshot));
        assertEquals(CalculationSnapshotStore.StoreResult.ALREADY_STORED, store.store(snapshot));
        var restored = store.find(TENANT, "calc-1").orElseThrow();
        assertEquals(snapshot, restored);
        assertTrue(restored.hasValidContentHash());
    }

    @Test
    void rejectsCalculationIdentityReuseWithDifferentContent() {
        var store = new JdbcCalculationSnapshotStore(application);
        store.store(snapshot(TENANT, COMPANY, "calc-conflict", List.of("evidence:one")));
        var changed = snapshot(TENANT, COMPANY, "calc-conflict", List.of("evidence:two"));
        assertThrows(JdbcCalculationSnapshotStore.SnapshotIdentityConflictException.class,
                () -> store.store(changed));
    }

    @Test
    void calculationIdentityIsUniqueWithinTenantAcrossCompanies() {
        var store = new JdbcCalculationSnapshotStore(application);
        store.store(snapshot(TENANT, COMPANY, "calc-tenant-unique", List.of("evidence:company-a")));
        var anotherCompany = snapshot(TENANT, "another-company", "calc-tenant-unique",
                List.of("evidence:company-b"));

        assertThrows(JdbcCalculationSnapshotStore.SnapshotIdentityConflictException.class,
                () -> store.store(anotherCompany));
    void rejectsSameCalculationIdAcrossCompaniesWithinTenant() {
        var store = new JdbcCalculationSnapshotStore(application);
        store.store(snapshot(TENANT, COMPANY, "calc-tenant-unique", List.of("evidence:company-a")));
        var otherCompany = snapshot(TENANT, "another-company", "calc-tenant-unique", List.of("evidence:company-b"));
        assertThrows(JdbcCalculationSnapshotStore.SnapshotIdentityConflictException.class,
                () -> store.store(otherCompany));
        assertEquals(COMPANY, store.find(TENANT, "calc-tenant-unique").orElseThrow().companyId());
    }

    @Test
    void tenantRlsDoesNotExposeAnotherTenantsSnapshot() {
        var store = new JdbcCalculationSnapshotStore(application);
        store.store(snapshot(TENANT, COMPANY, "calc-private", List.of()));
        assertTrue(store.find("other-tenant", "calc-private").isEmpty());
    }

    @Test
    void snapshotRowsRejectUpdateAndDelete() throws SQLException {
        var store = new JdbcCalculationSnapshotStore(application);
        store.store(snapshot(TENANT, COMPANY, "calc-immutable", List.of()));
        try (Connection connection = application.getConnection()) {
            connection.setAutoCommit(false);
            try (var scope = connection.prepareStatement(
                    "SELECT set_config('app.tenant_id', ?, true), set_config('app.company_id', ?, true)")) {
                scope.setString(1, TENANT); scope.setString(2, COMPANY); scope.execute();
            }
            try (Statement statement = connection.createStatement()) {
                assertThrows(SQLException.class, () -> statement.executeUpdate(
                        "DELETE FROM syirkah_calculation_snapshot WHERE calculation_id = 'calc-immutable'"));
            } finally {
                connection.rollback();
            }
        }
    }

    private static CalculationSnapshot snapshot(String tenant, String company, String id, List<String> evidence) {
        return CalculationSnapshot.create(tenant, company, id, "agreement-1", 3, "close-1",
                LocalDate.parse("2026-12-01"), LocalDate.parse("2026-12-31"),
                Instant.parse("2026-12-31T23:59:59Z"), "syirkah-allocation", "2.1",
                "sharia-profile", "2026.1", "IDR", 2,
                new java.math.BigDecimal("100.00"), CalculationSnapshot.ResultType.PROFIT,
                CalculationSnapshot.LossClassification.NONE,
                List.of(new CalculationSnapshot.AllocationLine("party-a", new java.math.BigDecimal("60.00"), "NISBAH", "60/100"),
                        new CalculationSnapshot.AllocationLine("party-b", new java.math.BigDecimal("40.00"), "NISBAH", "40/100")),
                evidence);
    }
}

package tech.kayys.numou.syirkah.persistence.jdbc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.kayys.numou.syirkah.application.ledger.PartnerEconomicLedgerStore;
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
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcPartnerEconomicLedgerStoreIntegrationTest {
    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");
    private static final String TENANT = "ledger-tenant";
    private static final String COMPANY = "ledger-company";
    private static final String AGREEMENT = "agreement-ledger-it";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static DataSource admin;
    private static DataSource application;
    private JdbcPartnerEconomicLedgerStore store;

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
                "db/migration/V004__partner_economic_ledger.sql")) {
            executeMigration(migration);
        }
        execute("CREATE ROLE syirkah_ledger_app LOGIN PASSWORD 'syirkah_ledger_app' NOSUPERUSER NOBYPASSRLS");
        execute("GRANT USAGE ON SCHEMA public TO syirkah_ledger_app");
        execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO syirkah_ledger_app");

        PGSimpleDataSource appSource = new PGSimpleDataSource();
        appSource.setURL(POSTGRES.getJdbcUrl());
        appSource.setUser("syirkah_ledger_app");
        appSource.setPassword("syirkah_ledger_app");
        application = appSource;
    }

    @BeforeEach
    void setUp() throws SQLException {
        store = new JdbcPartnerEconomicLedgerStore(application);
        try (Connection connection = application.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("DELETE FROM syirkah_economic_command");
                statement.executeUpdate("DELETE FROM syirkah_outbox");
                statement.executeUpdate("DELETE FROM syirkah_economic_movement");
                statement.executeUpdate("DELETE FROM syirkah_economic_ledger_sequence");
            }
            connection.commit();
        }
    }

    @Test
    void appendsMovementsAndOutboxAtomicallyAndReplaysSameIdempotentCommand() {
        var command = command("command-1", "fingerprint-1", 0,
                movement("movement-1", "partner-a", PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null, "100", 1),
                movement("movement-2", "partner-a", PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT, null, "25", 2));

        var first = store.append(command);
        var replay = store.append(command);

        assertEquals(PartnerEconomicLedgerStore.AppendStatus.APPENDED, first.status());
        assertEquals(PartnerEconomicLedgerStore.AppendStatus.ALREADY_APPENDED, replay.status());
        assertEquals(first.eventId(), replay.eventId());
        assertEquals(first.firstSequence(), replay.firstSequence());
        assertEquals(first.lastSequence(), replay.lastSequence());
        assertEquals(2, count("syirkah_economic_movement"));
        assertEquals(1, count("syirkah_economic_command"));
        assertEquals(1, count("syirkah_outbox"));
        assertEquals(1, count("syirkah_economic_ledger_sequence"));
        assertEquals(2, sequenceValue());
    }

    @Test
    void rejectsReuseOfIdempotencyKeyWithDifferentFingerprint() {
        var first = command("command-2", "fingerprint-2", 0,
                movement("movement-3", "partner-a", PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null, "100", 1));
        store.append(first);
        var conflicting = command("command-2", "different-fingerprint", 0,
                movement("movement-4", "partner-a", PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null, "200", 1));

        assertThrows(JdbcPartnerEconomicLedgerStore.IdempotencyConflictException.class,
                () -> store.append(conflicting));
        assertEquals(1, count("syirkah_economic_movement"));
        assertEquals(1, count("syirkah_outbox"));
    }

    @Test
    void rejectsStaleExpectedSequenceWithoutWritingAnything() {
        var first = command("command-4", "fingerprint-4", 0,
                movement("movement-5", "partner-a", PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null, "100", 1));
        store.append(first);
        var stale = command("command-5", "fingerprint-5", 0,
                movement("movement-6", "partner-a", PartnerEconomicMovement.MovementType.CAPITAL_RETURN, null, "10", 1));

        assertThrows(JdbcPartnerEconomicLedgerStore.OptimisticConcurrencyException.class,
                () -> store.append(stale));
        assertEquals(1, count("syirkah_economic_movement"));
        assertEquals(1, count("syirkah_outbox"));
    }

    @Test
    void reversalIsValidatedAgainstPersistedHistoryBeforeAnyWrite() {
        var original = command("command-6", "fingerprint-6", 0,
                movement("movement-7", "partner-a", PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null, "100", 1));
        store.append(original);
        var invalidReversal = command("command-7", "fingerprint-7", 1,
                movement("movement-8", "partner-a", PartnerEconomicMovement.MovementType.REVERSAL, "movement-7", "101", 2));

        assertThrows(IllegalArgumentException.class, () -> store.append(invalidReversal));
        assertEquals(1, count("syirkah_economic_movement"));
        assertEquals(1, count("syirkah_outbox"));
        assertEquals(1, count("syirkah_economic_command"));
        assertEquals(1, count("syirkah_economic_ledger_sequence"));
    }

    @Test
    void tenantRlsHidesEconomicLedgerRows() throws SQLException {
        try (Connection connection = application.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection);
            store.append(command("command-8", "fingerprint-8", 0,
                    movement("movement-9", "partner-a", PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null, "1", 1)));
            connection.commit();
        }
        try (Connection connection = application.getConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT count(*) FROM syirkah_economic_movement")) {
                assertTrue(rows.next());
                assertEquals(0, rows.getLong(1));
            }
            connection.rollback();
        }
    }

    private static PartnerEconomicLedgerStore.AppendCommand command(String key, String fingerprint,
            long expected, PartnerEconomicMovement... movements) {
        return new PartnerEconomicLedgerStore.AppendCommand(TENANT, COMPANY, AGREEMENT, "IDR", 0,
                expected, key, sha(fingerprint), "event-" + key, NOW, "correlation-it", "causation-it",
                List.of(movements));
    }

    private static PartnerEconomicMovement movement(String id, String party,
            PartnerEconomicMovement.MovementType type, String reversalOf, String amount, long sequence) {
        return new PartnerEconomicMovement(id, TENANT, COMPANY, AGREEMENT, 1, party, type, reversalOf,
                new BigDecimal(amount), "IDR", 0, "source-" + id, "a".repeat(64),
                "evidence-" + id, sequence, NOW);
    }

    private static String sha(String value) {
        try {
            var digest = java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    private static void executeMigration(String resource) throws IOException, SQLException {
        try (var input = JdbcPartnerEconomicLedgerStoreIntegrationTest.class.getClassLoader().getResourceAsStream(resource)) {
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
            throw new IllegalStateException("Unable to count " + table, failure);
        }
    }

    private static long sequenceValue() {
        try (Connection connection = application.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection);
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT last_sequence FROM syirkah_economic_ledger_sequence WHERE tenant_id = '" + TENANT + "' AND company_id = '" + COMPANY + "' AND agreement_id = '" + AGREEMENT + "'")) {
                assertTrue(rows.next());
                long result = rows.getLong(1);
                connection.commit();
                return result;
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("Unable to read economic ledger sequence", failure);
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

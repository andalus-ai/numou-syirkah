package tech.kayys.numou.syirkah.persistence.jdbc;

import static org.junit.jupiter.api.Assertions.*;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import tech.kayys.numou.syirkah.application.outbox.transport.EventSchemaRegistry;
import tech.kayys.numou.syirkah.application.outbox.transport.ReceivedEvent;

@Testcontainers(disabledWithoutDocker = true)
class JdbcConsumerEventProcessorIntegrationTest {
    private static final String TENANT = "tenant-consumer-it";
    private static final String COMPANY = "company-consumer-it";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine");

    private static PGSimpleDataSource dataSource;
    private JdbcInboxPort inbox;

    @BeforeAll
    static void createSchema() throws Exception {
        PGSimpleDataSource admin = new PGSimpleDataSource();
        admin.setURL(POSTGRES.getJdbcUrl());
        admin.setUser(POSTGRES.getUsername());
        admin.setPassword(POSTGRES.getPassword());
        try (Connection connection = admin.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE syirkah_inbox (
                        tenant_id varchar(128) NOT NULL,
                        company_id varchar(128) NOT NULL,
                        consumer_name varchar(128) NOT NULL,
                        event_id varchar(128) NOT NULL,
                        received_at timestamptz NOT NULL DEFAULT now(),
                        PRIMARY KEY (tenant_id, company_id, consumer_name, event_id)
                    )
                    """);
            statement.execute("""
                    CREATE TABLE consumer_effect (
                        tenant_id varchar(128) NOT NULL,
                        company_id varchar(128) NOT NULL,
                        event_id varchar(128) NOT NULL,
                        effect_value varchar(128) NOT NULL,
                        PRIMARY KEY (tenant_id, company_id, event_id)
                    )
                    """);
            statement.execute("ALTER TABLE syirkah_inbox ENABLE ROW LEVEL SECURITY");
            statement.execute("ALTER TABLE syirkah_inbox FORCE ROW LEVEL SECURITY");
            statement.execute("""
                    CREATE POLICY inbox_scope ON syirkah_inbox
                    USING (tenant_id = current_setting('app.tenant_id', true)
                       AND company_id = current_setting('app.company_id', true))
                    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
                            AND company_id = current_setting('app.company_id', true))
                    """);
            statement.execute("ALTER TABLE consumer_effect ENABLE ROW LEVEL SECURITY");
            statement.execute("ALTER TABLE consumer_effect FORCE ROW LEVEL SECURITY");
            statement.execute("""
                    CREATE POLICY effect_scope ON consumer_effect
                    USING (tenant_id = current_setting('app.tenant_id', true)
                       AND company_id = current_setting('app.company_id', true))
                    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
                            AND company_id = current_setting('app.company_id', true))
                    """);
            statement.execute("CREATE ROLE consumer_app LOGIN PASSWORD 'consumer_app' NOSUPERUSER NOBYPASSRLS");
            statement.execute("GRANT USAGE ON SCHEMA public TO consumer_app");
            statement.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO consumer_app");
        }
        dataSource = new PGSimpleDataSource();
        dataSource.setURL(POSTGRES.getJdbcUrl());
        dataSource.setUser("consumer_app");
        dataSource.setPassword("consumer_app");
    }

    @BeforeEach
    void setUp() throws Exception {
        inbox = new JdbcInboxPort(dataSource);
        try (Connection connection = adminConnection(); Statement statement = connection.createStatement()) {
            statement.execute("TRUNCATE consumer_effect, syirkah_inbox");
        }
    }

    @Test
    void commitsInboxAndBusinessEffectTogetherAndDeduplicatesRedelivery() throws Exception {
        AtomicInteger handled = new AtomicInteger();
        var processor = processor((connection, validated) -> {
            handled.incrementAndGet();
            insertEffect(connection, validated.event());
        });

        assertEquals(tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerEventProcessor
                .ProcessingResult.APPLIED, processor.process(validated("event-1")));
        assertEquals(tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerEventProcessor
                .ProcessingResult.DUPLICATE, processor.process(validated("event-1")));

        assertEquals(1, handled.get());
        assertEquals(1, count("syirkah_inbox"));
        assertEquals(1, count("consumer_effect"));
    }

    @Test
    void handlerFailureRollsBackInboxAndBusinessWrites() {
        var processor = processor((connection, validated) -> {
            insertEffect(connection, validated.event());
            throw new IllegalStateException("simulate handler failure");
        });

        assertThrows(IllegalStateException.class, () -> processor.process(validated("event-rollback")));
        assertEquals(0, count("syirkah_inbox"));
        assertEquals(0, count("consumer_effect"));
    }

    @Test
    void redeliveryAfterDatabaseCommitDoesNotRepeatEffects() throws Exception {
        AtomicInteger handled = new AtomicInteger();
        var processor = processor((connection, validated) -> {
            handled.incrementAndGet();
            insertEffect(connection, validated.event());
        });

        // Simulate successful database commit followed by process death before broker ack.
        assertEquals(tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerEventProcessor
                .ProcessingResult.APPLIED, processor.process(validated("event-crash-window")));
        // Broker redelivers the same immutable event identity after restart.
        assertEquals(tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerEventProcessor
                .ProcessingResult.DUPLICATE, processor.process(validated("event-crash-window")));

        assertEquals(1, handled.get());
        assertEquals(1, count("consumer_effect"));
    }

    @Test
    void tenantScopeIsAppliedToInboxAndHandlerConnection() throws Exception {
        var processor = processor((connection, validated) -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "INSERT INTO consumer_effect (tenant_id, company_id, event_id, effect_value) VALUES (?, ?, ?, ?)")) {
                statement.setString(1, validated.event().tenantId());
                statement.setString(2, validated.event().companyId());
                statement.setString(3, validated.event().eventId());
                statement.setString(4, "scoped");
                statement.executeUpdate();
            }
            try (Statement statement = connection.createStatement();
                 ResultSet rows = statement.executeQuery("SELECT count(*) FROM consumer_effect")) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
        });

        processor.process(validated("event-tenant"));
        assertEquals(1, count("consumer_effect"));
    }

    private JdbcConsumerEventProcessor processor(JdbcConsumerEventProcessor.JdbcConsumerEventHandler handler) {
        return new JdbcConsumerEventProcessor(inbox, "syirkah-test-consumer", handler);
    }

    private static EventSchemaRegistry.ValidatedEvent validated(String eventId) {
        var event = new ReceivedEvent(eventId, TENANT, COMPANY, "TestAggregate", "aggregate-1",
                1, "TestEvent", 1, Instant.parse("2026-12-30T00:00:00Z"),
                "application/json", new byte[]{1});
        return new EventSchemaRegistry.ValidatedEvent(event);
    }

    private static void insertEffect(Connection connection, ReceivedEvent event) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO consumer_effect (tenant_id, company_id, event_id, effect_value) VALUES (?, ?, ?, ?)")) {
            statement.setString(1, event.tenantId());
            statement.setString(2, event.companyId());
            statement.setString(3, event.eventId());
            statement.setString(4, "processed");
            statement.executeUpdate();
        }
    }

    private static int count(String table) {
        try (Connection connection = adminConnection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
            assertTrue(rows.next());
            return rows.getInt(1);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static Connection adminConnection() throws Exception {
        PGSimpleDataSource admin = new PGSimpleDataSource();
        admin.setURL(POSTGRES.getJdbcUrl());
        admin.setUser(POSTGRES.getUsername());
        admin.setPassword(POSTGRES.getPassword());
        return admin.getConnection();
    }
}

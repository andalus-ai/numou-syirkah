package tech.kayys.numou.syirkah.messaging.runtime;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import tech.kayys.numou.syirkah.application.outbox.transport.EventCodec;
import tech.kayys.numou.syirkah.application.outbox.transport.EventSchemaRegistry;
import tech.kayys.numou.syirkah.messaging.kafka.TrustedTenantCompanyScope;
import tech.kayys.numou.syirkah.messaging.kafka.TrustedTenantCompanyScopeResolver;

@Testcontainers(disabledWithoutDocker = true)
class KafkaPostgresRuntimeEndToEndIntegrationTest {
    private static final String TENANT = "tenant-runtime-e2e";
    private static final String COMPANY = "company-runtime-e2e";
    private static final String FOREIGN_TENANT = "tenant-runtime-foreign";
    private static final String EVENT_ID = "event-runtime-e2e";
    private static final String EVENT_TYPE = "SyirkahRuntimeE2E";
    private static final String AGGREGATE_TYPE = "SyirkahArrangement";
    private static final String AGGREGATE_ID = "arrangement-runtime-e2e";
    private static final Instant OCCURRED_AT = Instant.parse("2026-12-30T00:00:00Z");
    private static final byte[] BODY = "{\"value\":\"durable-event\"}".getBytes(StandardCharsets.UTF_8);

    @Container
    static final PostgreSQLContainer<?> POSTGRES =
            new PostgreSQLContainer<>("postgres:16-alpine");

    @Container
    static final KafkaContainer KAFKA =
            new KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0"));

    private static PGSimpleDataSource appDataSource;
    private static String topic;
    private static String groupId;

    @BeforeAll
    static void prepareInfrastructure() throws Exception {
        topic = "syirkah-runtime-e2e-" + UUID.randomUUID();
        groupId = "syirkah-runtime-e2e-" + UUID.randomUUID();

        PGSimpleDataSource admin = new PGSimpleDataSource();
        admin.setURL(POSTGRES.getJdbcUrl());
        admin.setUser(POSTGRES.getUsername());
        admin.setPassword(POSTGRES.getPassword());
        try (Connection connection = admin.getConnection(); Statement sql = connection.createStatement()) {
            sql.execute("""
                    CREATE TABLE syirkah_outbox (
                        event_id varchar(128) PRIMARY KEY,
                        tenant_id varchar(128) NOT NULL,
                        company_id varchar(128) NOT NULL,
                        aggregate_type varchar(64) NOT NULL,
                        aggregate_id varchar(128) NOT NULL,
                        aggregate_sequence bigint NOT NULL,
                        event_type varchar(128) NOT NULL,
                        schema_version integer NOT NULL,
                        payload jsonb NOT NULL,
                        occurred_at timestamptz NOT NULL,
                        published_at timestamptz,
                        delivered_at timestamptz,
                        attempts integer NOT NULL DEFAULT 0,
                        attempts_in_cycle integer NOT NULL DEFAULT 0,
                        last_error text,
                        delivery_state varchar(16) NOT NULL DEFAULT 'PENDING',
                        next_attempt_at timestamptz NOT NULL DEFAULT now(),
                        claimed_by varchar(128),
                        lease_token uuid,
                        lease_until timestamptz,
                        dead_lettered_at timestamptz,
                        CONSTRAINT uq_outbox_aggregate_sequence
                            UNIQUE (tenant_id, company_id, aggregate_type, aggregate_id, aggregate_sequence),
                        CONSTRAINT ck_outbox_lease CHECK ((delivery_state = 'IN_FLIGHT') =
                            (claimed_by IS NOT NULL AND lease_token IS NOT NULL AND lease_until IS NOT NULL))
                    )
                    """);
            // Simulate broker acceptance followed by a transient PostgreSQL outbox-ack failure.
            // The first PUBLISHED transition rolls back; the dispatcher schedules the same event for retry.
            sql.execute("""
                    CREATE FUNCTION fail_first_outbox_ack() RETURNS trigger
                    LANGUAGE plpgsql AS $
                    BEGIN
                        IF OLD.event_id = 'event-runtime-e2e'
                           AND OLD.delivery_state = 'IN_FLIGHT'
                           AND NEW.delivery_state = 'PUBLISHED'
                           AND OLD.attempts = 1 THEN
                            RAISE EXCEPTION 'simulated database acknowledgement failure after broker publish';
                        END IF;
                        RETURN NEW;
                    END;
                    $
                    """);
            sql.execute("""
                    CREATE TRIGGER fail_first_outbox_ack_trigger
                    BEFORE UPDATE ON syirkah_outbox
                    FOR EACH ROW EXECUTE FUNCTION fail_first_outbox_ack()
                    """);
            sql.execute("""
                    CREATE TABLE syirkah_inbox (
                        tenant_id varchar(128) NOT NULL,
                        company_id varchar(128) NOT NULL,
                        consumer_name varchar(128) NOT NULL,
                        event_id varchar(128) NOT NULL,
                        received_at timestamptz NOT NULL DEFAULT now(),
                        PRIMARY KEY (tenant_id, company_id, consumer_name, event_id)
                    )
                    """);
            sql.execute("""
                    CREATE TABLE consumer_effect (
                        tenant_id varchar(128) NOT NULL,
                        company_id varchar(128) NOT NULL,
                        event_id varchar(128) NOT NULL,
                        effect_value varchar(128) NOT NULL,
                        PRIMARY KEY (tenant_id, company_id, event_id)
                    )
                    """);
            for (String table : List.of("syirkah_outbox", "syirkah_inbox", "consumer_effect")) {
                sql.execute("ALTER TABLE " + table + " ENABLE ROW LEVEL SECURITY");
                sql.execute("ALTER TABLE " + table + " FORCE ROW LEVEL SECURITY");
                sql.execute("CREATE POLICY " + table + "_scope ON " + table + """
                        USING (tenant_id = current_setting('app.tenant_id', true)
                           AND company_id = current_setting('app.company_id', true))
                        WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
                                AND company_id = current_setting('app.company_id', true))
                        """);
            }
            sql.execute("CREATE ROLE runtime_app LOGIN PASSWORD 'runtime_app' NOSUPERUSER NOBYPASSRLS");
            sql.execute("GRANT USAGE ON SCHEMA public TO runtime_app");
            sql.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON syirkah_outbox, syirkah_inbox, consumer_effect TO runtime_app");
            insertOutbox(connection, EVENT_ID, TENANT, COMPANY);
            insertOutbox(connection, "foreign-event-not-claimable", FOREIGN_TENANT, "company-foreign");
            insertEffect(connection, FOREIGN_TENANT, "company-foreign", "foreign-existing-effect");
        }
        appDataSource = new PGSimpleDataSource();
        appDataSource.setURL(POSTGRES.getJdbcUrl());
        appDataSource.setUser("runtime_app");
        appDataSource.setPassword("runtime_app");

        try (AdminClient adminClient = AdminClient.create(Map.of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            adminClient.createTopics(List.of(new NewTopic(topic, 1, (short) 1),
                    new NewTopic(topic + "-dlq", 1, (short) 1))).all().get(20, TimeUnit.SECONDS);
        }
    }

    @Test
    void deliversPostgresOutboxThroughKafkaAndCommitsInboxEffectsBeforeOffset() throws Exception {
        Properties producer = new Properties();
        producer.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        producer.put(ProducerConfig.CLIENT_ID_CONFIG, "syirkah-runtime-e2e-producer");
        Properties consumer = new Properties();
        consumer.put("bootstrap.servers", KAFKA.getBootstrapServers());
        consumer.put("group.id", groupId);
        consumer.put("auto.offset.reset", "earliest");
        Properties quarantineProducer = new Properties();
        quarantineProducer.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());

        EventCodec codec = envelope -> new tech.kayys.numou.syirkah.application.outbox.transport.EncodedEventMessage(
                envelope.eventId(), "application/json", envelope.eventType(), envelope.schemaVersion(),
                envelope.payload().getBytes(StandardCharsets.UTF_8));
        EventSchemaRegistry schemas = EventSchemaRegistry.builder()
                .register(EVENT_TYPE, 1, "application/json", body -> {
                    String payload = new String(body, StandardCharsets.UTF_8);
                    if (!payload.contains("durable-event")) throw new IllegalArgumentException("unexpected payload");
                }).build();

        TrustedTenantCompanyScopeResolver trustedResolver =
                record -> new TrustedTenantCompanyScope(TENANT, COMPANY);
        KafkaSyirkahRuntimeConfig config = new KafkaSyirkahRuntimeConfig(
                TENANT, COMPANY, "outbox-runtime-e2e", "consumer-runtime-e2e",
                "syirkah-runtime-e2e", topic, topic + "-dlq",
                10, 10, 5,
                Duration.ofSeconds(10), Duration.ofSeconds(30),
                Duration.ZERO, Duration.ofMillis(100),
                Duration.ofMillis(200), Duration.ofMillis(50),
                Duration.ofMillis(100), Duration.ofSeconds(2),
                Duration.ofMillis(100), Duration.ofSeconds(10),
                producer, consumer, quarantineProducer);

        try (KafkaSyirkahRuntime runtime = KafkaSyirkahRuntime.create(
                config, appDataSource, codec, schemas,
                (connection, validated) -> {
                    var event = validated.event();
                    try (PreparedStatement insert = connection.prepareStatement("""
                            INSERT INTO consumer_effect
                                (tenant_id, company_id, event_id, effect_value)
                            VALUES (?, ?, ?, ?)
                            """)) {
                        insert.setString(1, event.tenantId());
                        insert.setString(2, event.companyId());
                        insert.setString(3, event.eventId());
                        insert.setString(4, new String(event.body(), StandardCharsets.UTF_8));
                        insert.executeUpdate();
                    }
                    try (PreparedStatement query = connection.prepareStatement(
                            "SELECT count(*) FROM consumer_effect WHERE tenant_id = ?")) {
                        query.setString(1, FOREIGN_TENANT);
                        try (ResultSet rows = query.executeQuery()) {
                            assertTrue(rows.next());
                            assertEquals(0, rows.getInt(1), "RLS must hide another tenant's business effects");
                        }
                    }
                }, trustedResolver, Clock.systemUTC(), null, null)) {
            runtime.start();
            await(() -> "PUBLISHED".equals(outboxState(EVENT_ID))
                    && outboxAttempts(EVENT_ID) >= 2
                    && countForScope("syirkah_inbox", TENANT, COMPANY) == 1
                    && countForScope("consumer_effect", TENANT, COMPANY) == 1
                    && committedOffset(groupId) >= 2,
                    Duration.ofSeconds(45), "ambiguous broker acknowledgement, outbox retry and inbox deduplication");

            assertEquals("PENDING", outboxState("foreign-event-not-claimable"),
                    "the scoped outbox worker must not claim another tenant's event");
            assertEquals(2, outboxAttempts(EVENT_ID),
                    "the simulated first database acknowledgement failure must cause one republish");
            assertEquals(1, countForScope("syirkah_inbox", TENANT, COMPANY));
            assertEquals(1, countForScope("consumer_effect", TENANT, COMPANY),
                    "duplicate Kafka delivery must not repeat the transactional business effect");
            assertEquals("PUBLISHED", outboxState(EVENT_ID));
        }
    }

    private static void insertOutbox(Connection connection, String eventId, String tenant, String company)
            throws Exception {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO syirkah_outbox
                    (event_id, tenant_id, company_id, aggregate_type, aggregate_id,
                     aggregate_sequence, event_type, schema_version, payload, occurred_at)
                VALUES (?, ?, ?, ?, ?, 1, ?, 1, ?::jsonb, ?)
                """)) {
            insert.setString(1, eventId);
            insert.setString(2, tenant);
            insert.setString(3, company);
            insert.setString(4, AGGREGATE_TYPE);
            insert.setString(5, AGGREGATE_ID + "-" + tenant);
            insert.setString(6, EVENT_TYPE);
            insert.setString(7, new String(BODY, StandardCharsets.UTF_8));
            insert.setObject(8, OCCURRED_AT);
            insert.executeUpdate();
        }
    }

    private static void insertEffect(Connection connection, String tenant, String company, String eventId)
            throws Exception {
        try (PreparedStatement insert = connection.prepareStatement("""
                INSERT INTO consumer_effect (tenant_id, company_id, event_id, effect_value)
                VALUES (?, ?, ?, 'existing')
                """)) {
            insert.setString(1, tenant);
            insert.setString(2, company);
            insert.setString(3, eventId);
            insert.executeUpdate();
        }
    }

    private static String outboxState(String eventId) throws Exception {
        try (Connection connection = adminConnection(); PreparedStatement query = connection.prepareStatement(
                "SELECT delivery_state FROM syirkah_outbox WHERE event_id = ?")) {
            query.setString(1, eventId);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    private static int outboxAttempts(String eventId) throws Exception {
        try (Connection connection = adminConnection(); PreparedStatement query = connection.prepareStatement(
                "SELECT attempts FROM syirkah_outbox WHERE event_id = ?")) {
            query.setString(1, eventId);
            try (ResultSet rows = query.executeQuery()) {
                return rows.next() ? rows.getInt(1) : 0;
            }
        }
    }

    private static int countForScope(String table, String tenant, String company) throws Exception {
        if (!List.of("syirkah_inbox", "consumer_effect").contains(table)) {
            throw new IllegalArgumentException("unexpected table");
        }
        try (Connection connection = adminConnection(); PreparedStatement query = connection.prepareStatement(
                "SELECT count(*) FROM " + table + " WHERE tenant_id = ? AND company_id = ?")) {
            query.setString(1, tenant);
            query.setString(2, company);
            try (ResultSet rows = query.executeQuery()) {
                assertTrue(rows.next());
                return rows.getInt(1);
            }
        }
    }

    private static Connection adminConnection() throws Exception {
        PGSimpleDataSource admin = new PGSimpleDataSource();
        admin.setURL(POSTGRES.getJdbcUrl());
        admin.setUser(POSTGRES.getUsername());
        admin.setPassword(POSTGRES.getPassword());
        return admin.getConnection();
    }

    private static void await(CheckedCondition condition, Duration timeout, String description) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        Throwable lastFailure = null;
        while (System.nanoTime() < deadline) {
            try {
                if (condition.evaluate()) return;
            } catch (Throwable failure) {
                lastFailure = failure;
            }
            Thread.sleep(100);
        }
        AssertionError failure = new AssertionError("Timed out waiting for " + description);
        if (lastFailure != null) failure.initCause(lastFailure);
        throw failure;
    }

    @FunctionalInterface
    private interface CheckedCondition {
        boolean evaluate() throws Exception;
    }
}

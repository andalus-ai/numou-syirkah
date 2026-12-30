package tech.kayys.numou.syirkah.persistence.jdbc;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import tech.kayys.numou.syirkah.application.outbox.OutboxDispatchPort;
import tech.kayys.numou.syirkah.application.outbox.OutboxDispatcher;
import tech.kayys.numou.syirkah.application.outbox.transport.EncodedEventMessage;
import tech.kayys.numou.syirkah.application.outbox.transport.EventCodec;
import tech.kayys.numou.syirkah.application.outbox.transport.EventEnvelope;
import tech.kayys.numou.syirkah.application.outbox.transport.EventSchemaRegistry;
import tech.kayys.numou.syirkah.application.outbox.transport.OutboxTransportPublisher;
import tech.kayys.numou.syirkah.application.outbox.transport.ReceivedEvent;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerEventSource;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerFailureClassifier;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerRuntime;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerRuntimeConfig;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerRuntimeObserver;

@Testcontainers(disabledWithoutDocker = true)
class OutboxToInboxEndToEndIntegrationTest {
    private static final String TENANT = "outbox-inbox-tenant";
    private static final String COMPANY = "outbox-inbox-company";
    private static final String EVENT_ID = "partner-ledger-event-1";
    private static final String EVENT_TYPE = "PartnerEconomicMovementsAppended";
    private static final Instant OCCURRED_AT = Instant.parse("2026-12-30T00:00:00Z");
    private static final String PAYLOAD = "{\"agreementId\":\"agreement-1\",\"sequence\":1}";

    @Container
    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine");

    private static PGSimpleDataSource application;

    @BeforeAll
    static void migrate() throws Exception {
        PGSimpleDataSource admin = new PGSimpleDataSource();
        admin.setURL(POSTGRES.getJdbcUrl());
        admin.setUser(POSTGRES.getUsername());
        admin.setPassword(POSTGRES.getPassword());
        for (String migration : List.of(
                "db/migration/V001__syirkah_application.sql",
                "db/migration/V002__syirkah_agreement_sequence.sql",
                "db/migration/V003__syirkah_outbox_delivery.sql")) {
            executeMigration(admin, migration);
        }
        try (Connection connection = admin.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE consumer_effect (
                        tenant_id varchar(128) NOT NULL,
                        company_id varchar(128) NOT NULL,
                        event_id varchar(128) NOT NULL,
                        payload text NOT NULL,
                        PRIMARY KEY (tenant_id, company_id, event_id)
                    )
                    """);
            statement.execute("ALTER TABLE consumer_effect ENABLE ROW LEVEL SECURITY");
            statement.execute("ALTER TABLE consumer_effect FORCE ROW LEVEL SECURITY");
            statement.execute("""
                    CREATE POLICY consumer_effect_scope ON consumer_effect
                    USING (tenant_id = current_setting('app.tenant_id', true)
                       AND company_id = current_setting('app.company_id', true))
                    WITH CHECK (tenant_id = current_setting('app.tenant_id', true)
                            AND company_id = current_setting('app.company_id', true))
                    """);
            statement.execute("CREATE ROLE outbox_inbox_app LOGIN PASSWORD 'outbox_inbox_app' NOSUPERUSER NOBYPASSRLS");
            statement.execute("GRANT USAGE ON SCHEMA public TO outbox_inbox_app");
            statement.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO outbox_inbox_app");
        }
        application = new PGSimpleDataSource();
        application.setURL(POSTGRES.getJdbcUrl());
        application.setUser("outbox_inbox_app");
        application.setPassword("outbox_inbox_app");
    }

    @BeforeEach
    void clearDatabase() throws Exception {
        try (Connection connection = adminConnection(); Statement statement = connection.createStatement()) {
            statement.execute("TRUNCATE consumer_effect, syirkah_inbox, syirkah_outbox, syirkah_outbox_replay CASCADE");
        }
    }

    @Test
    void publishesOutboxThroughTransportAndProcessesInboxExactlyOnceAcrossAckFailureRedelivery() throws Exception {
        insertOutboxEvent();

        Queue<EncodedEventMessage> broker = new ArrayDeque<>();
        EventCodec codec = this::encode;
        OutboxTransportPublisher transport = new OutboxTransportPublisher(codec, broker::add);
        var dispatcher = new OutboxDispatcher(new JdbcOutboxDispatchPort(application), transport,
                Clock.systemUTC(), new OutboxDispatcher.RetryPolicy(Duration.ofMillis(10), Duration.ofSeconds(1)), 3);

        var dispatched = dispatcher.dispatch(new OutboxDispatchPort.ClaimRequest(
                TENANT, COMPANY, "integration-publisher", 10, Duration.ofMinutes(1)));
        assertEquals(new OutboxDispatcher.DispatchResult(1, 1, 0, 0, 0), dispatched);
        assertEquals(1, broker.size());
        assertEquals("PUBLISHED", outboxState());

        AtomicBoolean failFirstAcknowledgement = new AtomicBoolean(true);
        ConsumerEventSource source = timeout -> {
            EncodedEventMessage message = broker.poll();
            if (message == null) return null;
            ReceivedEvent event = decode(message);
            return new ConsumerEventSource.EventDelivery() {
                @Override public ReceivedEvent event() { return event; }
                @Override public void acknowledge() {
                    if (failFirstAcknowledgement.compareAndSet(true, false)) {
                        throw new IllegalStateException("simulated process loss after inbox commit");
                    }
                }
                @Override public void retry(Duration delay, String reason) {
                    // Simulate broker redelivery with the original durable message identity.
                    broker.add(message);
                }
                @Override public void quarantine(String reason, Throwable failure) {
                    fail("valid event must not be quarantined: " + reason);
                }
            };
        };

        var schemas = EventSchemaRegistry.builder()
                .register(EVENT_TYPE, 1, "application/json", body -> {
                    String json = new String(body, StandardCharsets.UTF_8);
                    if (!json.startsWith("{") || !json.endsWith("}")) {
                        throw new IllegalArgumentException("invalid event JSON");
                    }
                }).build();
        var processor = new JdbcConsumerEventProcessor(new JdbcInboxPort(application),
                "partner-ledger-projection", (connection, validated) -> {
                    ReceivedEvent event = validated.event();
                    try (PreparedStatement statement = connection.prepareStatement("""
                            INSERT INTO consumer_effect (tenant_id, company_id, event_id, payload)
                            VALUES (?, ?, ?, ?)
                            """)) {
                        statement.setString(1, event.tenantId());
                        statement.setString(2, event.companyId());
                        statement.setString(3, event.eventId());
                        statement.setString(4, new String(event.body(), StandardCharsets.UTF_8));
                        statement.executeUpdate();
                    }
                });
        var runtime = new ConsumerRuntime(source, schemas, processor,
                ConsumerFailureClassifier.conservativeDefault(),
                new ConsumerRuntimeConfig("partner-ledger-projection", 1,
                        Duration.ofMillis(5), Duration.ofMillis(10), Duration.ofMillis(5),
                        Duration.ofSeconds(1)),
                ConsumerRuntimeObserver.noop(), Clock.fixed(OCCURRED_AT, ZoneOffset.UTC));

        var first = runtime.runOnce();
        assertEquals(1, first.retried());
        assertEquals(1, count("syirkah_inbox"));
        assertEquals(1, count("consumer_effect"));
        assertEquals(1, broker.size());

        var redelivery = runtime.runOnce();
        assertEquals(1, redelivery.duplicates());
        assertEquals(0, broker.size());
        assertEquals(1, count("syirkah_inbox"));
        assertEquals(1, count("consumer_effect"));
        String storedPayload = effectPayload();
        assertTrue(storedPayload.contains("\"agreementId\""));
        assertTrue(storedPayload.contains("\"agreement-1\""));
        assertTrue(storedPayload.contains("\"sequence\""));
        assertTrue(storedPayload.contains("1"));
    }

    private void insertOutboxEvent() throws SQLException {
        try (Connection connection = application.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection);
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO syirkah_outbox
                        (event_id, tenant_id, company_id, aggregate_type, aggregate_id,
                         aggregate_sequence, event_type, schema_version, payload, occurred_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb), ?)
                    """)) {
                statement.setString(1, EVENT_ID);
                statement.setString(2, TENANT);
                statement.setString(3, COMPANY);
                statement.setString(4, "SYIRKAH_PARTNER_LEDGER");
                statement.setString(5, "agreement-1");
                statement.setLong(6, 1);
                statement.setString(7, EVENT_TYPE);
                statement.setInt(8, 1);
                statement.setString(9, PAYLOAD);
                statement.setTimestamp(10, java.sql.Timestamp.from(OCCURRED_AT));
                statement.executeUpdate();
            }
            connection.commit();
        }
    }

    private EncodedEventMessage encode(EventEnvelope envelope) throws EventCodec.EventEncodingException {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (DataOutputStream output = new DataOutputStream(bytes)) {
                output.writeUTF(envelope.tenantId());
                output.writeUTF(envelope.companyId());
                output.writeUTF(envelope.aggregateType());
                output.writeUTF(envelope.aggregateId());
                output.writeLong(envelope.aggregateSequence());
                output.writeLong(envelope.occurredAt().toEpochMilli());
                output.writeUTF(envelope.payload());
            }
            return new EncodedEventMessage(envelope.eventId(), "application/vnd.numou.event-envelope",
                    envelope.eventType(), envelope.schemaVersion(), bytes.toByteArray());
        } catch (IOException failure) {
            throw new EventCodec.EventEncodingException("Unable to encode integration event", failure);
        }
    }

    private ReceivedEvent decode(EncodedEventMessage message) {
        try (DataInputStream input = new DataInputStream(new ByteArrayInputStream(message.body()))) {
            String tenantId = input.readUTF();
            String companyId = input.readUTF();
            String aggregateType = input.readUTF();
            String aggregateId = input.readUTF();
            long sequence = input.readLong();
            Instant occurredAt = Instant.ofEpochMilli(input.readLong());
            byte[] payload = input.readUTF().getBytes(StandardCharsets.UTF_8);
            if (input.available() != 0) throw new IllegalArgumentException("trailing transport bytes");
            return new ReceivedEvent(message.messageKey(), tenantId, companyId, aggregateType,
                    aggregateId, sequence, message.eventType(), message.schemaVersion(),
                    occurredAt, "application/json", payload);
        } catch (IOException failure) {
            throw new IllegalArgumentException("Unable to decode integration event", failure);
        }
    }

    private static String outboxState() throws SQLException {
        return queryString("SELECT delivery_state FROM syirkah_outbox WHERE event_id = '" + EVENT_ID + "'");
    }

    private static String effectPayload() throws SQLException {
        return queryString("SELECT payload FROM consumer_effect WHERE event_id = '" + EVENT_ID + "'");
    }

    private static String queryString(String sql) throws SQLException {
        try (Connection connection = application.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection);
            try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery(sql)) {
                assertTrue(rows.next());
                String value = rows.getString(1);
                connection.commit();
                return value;
            }
        }
    }

    private static int count(String table) throws SQLException {
        try (Connection connection = application.getConnection()) {
            connection.setAutoCommit(false);
            setScope(connection);
            try (Statement statement = connection.createStatement(); ResultSet rows = statement.executeQuery("SELECT count(*) FROM " + table)) {
                assertTrue(rows.next());
                int value = rows.getInt(1);
                connection.commit();
                return value;
            }
        }
    }

    private static void setScope(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT set_config('app.tenant_id', ?, true), set_config('app.company_id', ?, true)")) {
            statement.setString(1, TENANT);
            statement.setString(2, COMPANY);
            statement.execute();
        }
    }

    private static Connection adminConnection() throws SQLException {
        PGSimpleDataSource admin = new PGSimpleDataSource();
        admin.setURL(POSTGRES.getJdbcUrl());
        admin.setUser(POSTGRES.getUsername());
        admin.setPassword(POSTGRES.getPassword());
        return admin.getConnection();
    }

    private static void executeMigration(PGSimpleDataSource admin, String resource) throws Exception {
        try (var input = OutboxToInboxEndToEndIntegrationTest.class.getClassLoader()
                .getResourceAsStream(resource)) {
            if (input == null) throw new IOException("Missing migration " + resource);
            String sql = new String(input.readAllBytes(), StandardCharsets.UTF_8)
                    .replaceAll("(?m)^\\s*--.*$", "");
            for (String statement : sql.split(";")) {
                if (!statement.isBlank()) {
                    try (Connection connection = admin.getConnection(); Statement executor = connection.createStatement()) {
                        executor.execute(statement);
                    }
                }
            }
        }
    }
}

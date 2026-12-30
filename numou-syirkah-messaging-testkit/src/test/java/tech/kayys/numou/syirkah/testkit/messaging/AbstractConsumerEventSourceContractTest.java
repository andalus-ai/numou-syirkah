package tech.kayys.numou.syirkah.testkit.messaging;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import tech.kayys.numou.syirkah.application.outbox.transport.ReceivedEvent;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerEventSource;

public abstract class AbstractConsumerEventSourceContractTest {
    protected abstract BrokerFixture createFixture() throws Exception;

    protected ReceivedEvent sampleEvent(String eventId) {
        return new ReceivedEvent(eventId, "contract-tenant", "contract-company",
                "ContractAggregate", "aggregate-42", 7, "ContractEvent", 2,
                Instant.parse("2026-12-30T00:00:00Z"), "application/json",
                ("{\"eventId\":\"" + eventId + "\"}").getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    @Test
    void deliveryPreservesDurableIdentityScopeAndSchemaMetadata() throws Exception {
        try (BrokerFixture fixture = createFixture()) {
            ReceivedEvent expected = sampleEvent("contract-event-identity");
            fixture.enqueue(expected);
            ConsumerEventSource.EventDelivery delivery = fixture.source().receive(Duration.ofSeconds(5));
            assertNotNull(delivery);
            ReceivedEvent actual = delivery.event();
            assertEquals(expected.eventId(), actual.eventId());
            assertEquals(expected.tenantId(), actual.tenantId());
            assertEquals(expected.companyId(), actual.companyId());
            assertEquals(expected.aggregateType(), actual.aggregateType());
            assertEquals(expected.aggregateId(), actual.aggregateId());
            assertEquals(expected.aggregateSequence(), actual.aggregateSequence());
            assertEquals(expected.eventType(), actual.eventType());
            assertEquals(expected.schemaVersion(), actual.schemaVersion());
            assertEquals(expected.occurredAt(), actual.occurredAt());
            assertEquals(expected.contentType(), actual.contentType());
            assertArrayEquals(expected.body(), actual.body());
        }
    }

    @Test
    void acknowledgementIsDurableAndPreventsRedeliveryAfterConsumerRestart() throws Exception {
        try (BrokerFixture fixture = createFixture()) {
            ReceivedEvent expected = sampleEvent("contract-event-ack");
            fixture.enqueue(expected);
            ConsumerEventSource.EventDelivery delivery = fixture.source().receive(Duration.ofSeconds(5));
            assertNotNull(delivery);
            delivery.acknowledge();
            fixture.restartConsumer();
            assertTrue(fixture.isAcknowledged(expected.eventId()));
            assertNull(fixture.source().receive(Duration.ofMillis(250)));
        }
    }

    @Test
    void retryRetainsEventIdentityAndMakesDeliveryAvailableAgain() throws Exception {
        try (BrokerFixture fixture = createFixture()) {
            ReceivedEvent expected = sampleEvent("contract-event-retry");
            fixture.enqueue(expected);
            ConsumerEventSource.EventDelivery first = fixture.source().receive(Duration.ofSeconds(5));
            assertNotNull(first);
            first.retry(Duration.ZERO, "conformance retry");
            ConsumerEventSource.EventDelivery second = fixture.source().receive(Duration.ofSeconds(5));
            assertNotNull(second);
            assertEquals(expected.eventId(), second.event().eventId());
            assertEquals(expected.tenantId(), second.event().tenantId());
            assertEquals(expected.companyId(), second.event().companyId());
            assertEquals(expected.eventType(), second.event().eventType());
            assertEquals(expected.schemaVersion(), second.event().schemaVersion());
            assertArrayEquals(expected.body(), second.event().body());
            assertFalse(fixture.isAcknowledged(expected.eventId()));
        }
    }

    @Test
    void quarantineIsDurableBeforeTheDeliveryIsConsideredHandled() throws Exception {
        try (BrokerFixture fixture = createFixture()) {
            ReceivedEvent expected = sampleEvent("contract-event-quarantine");
            fixture.enqueue(expected);
            ConsumerEventSource.EventDelivery delivery = fixture.source().receive(Duration.ofSeconds(5));
            assertNotNull(delivery);
            delivery.quarantine("unsupported schema", new IllegalArgumentException("unsupported schema"));
            fixture.restartConsumer();
            assertTrue(fixture.isQuarantined(expected.eventId()));
            assertNull(fixture.source().receive(Duration.ofMillis(250)));
        }
    }

    public interface BrokerFixture extends AutoCloseable {
        void enqueue(ReceivedEvent event) throws Exception;
        ConsumerEventSource source();
        void restartConsumer() throws Exception;
        boolean isAcknowledged(String eventId) throws Exception;
        boolean isQuarantined(String eventId) throws Exception;
        @Override void close() throws Exception;
    }
}

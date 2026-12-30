package tech.kayys.numou.syirkah.testkit.messaging;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

import tech.kayys.numou.syirkah.application.outbox.transport.ReceivedEvent;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerEventSource;

/**
 * Reusable JUnit 5 contract suite for a broker-backed ConsumerEventSource.
 *
 * Provider tests extend this class and implement a fixture that uses the real
 * provider adapter and a disposable broker. The fixture's restart operation
 * must recreate the consumer connection while retaining broker-side state.
 */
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
            assertNotNull(delivery, "published event should be received");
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
            assertTrue(fixture.isAcknowledged(expected.eventId()),
                    "acknowledgement must be durably recorded by the broker");
            assertNull(fixture.source().receive(Duration.ofMillis(250)),
                    "acknowledged event must not be redelivered after restart");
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
            assertNotNull(second, "retry must make the delivery available again");
            assertEquals(expected.eventId(), second.event().eventId());
            assertEquals(expected.tenantId(), second.event().tenantId());
            assertEquals(expected.companyId(), second.event().companyId());
            assertEquals(expected.eventType(), second.event().eventType());
            assertEquals(expected.schemaVersion(), second.event().schemaVersion());
            assertArrayEquals(expected.body(), second.event().body());
            assertFalse(fixture.isAcknowledged(expected.eventId()),
                    "retry must not acknowledge the original event");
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
            assertTrue(fixture.isQuarantined(expected.eventId()),
                    "quarantine must survive consumer restart");
            assertNull(fixture.source().receive(Duration.ofMillis(250)),
                    "quarantined event must not remain on the normal delivery path");
        }
    }

    public interface BrokerFixture extends AutoCloseable {
        /** Publish a test event through the provider's broker-facing test fixture. */
        void enqueue(ReceivedEvent event) throws Exception;
        ConsumerEventSource source();
        /** Recreate consumer resources without deleting durable broker state. */
        void restartConsumer() throws Exception;
        boolean isAcknowledged(String eventId) throws Exception;
        boolean isQuarantined(String eventId) throws Exception;
        @Override void close() throws Exception;
    }
}

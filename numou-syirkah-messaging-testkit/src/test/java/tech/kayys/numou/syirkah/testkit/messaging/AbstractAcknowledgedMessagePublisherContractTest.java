package tech.kayys.numou.syirkah.testkit.messaging;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.Test;

import tech.kayys.numou.syirkah.application.outbox.transport.EncodedEventMessage;
import tech.kayys.numou.syirkah.application.outbox.transport.OutboxTransportPublisher.AcknowledgedMessagePublisher;

public abstract class AbstractAcknowledgedMessagePublisherContractTest {
    protected abstract PublisherFixture createFixture() throws Exception;

    protected EncodedEventMessage sampleMessage(String key) {
        return new EncodedEventMessage(key, "contract-tenant", "contract-company",
                "ContractAggregate", "aggregate-42", 7, Instant.parse("2026-12-30T00:00:00Z"),
                "application/json", "ContractEvent", 2,
                ("{\"eventId\":\"" + key + "\"}").getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void successfulPublishReturnsOnlyAfterBrokerAcknowledgement() throws Exception {
        try (PublisherFixture fixture = createFixture()) {
            EncodedEventMessage message = sampleMessage("contract-message-key");
            fixture.publisher().publishAndAwaitAcknowledgement(message);
            assertTrue(fixture.isAcknowledged(message.messageKey()));
            assertEquals(List.of(message.messageKey()), fixture.acceptedMessageKeys());
        }
    }

    @Test
    void acknowledgementFailureIsPropagatedRatherThanReportedAsSuccess() throws Exception {
        try (PublisherFixture fixture = createFixture()) {
            fixture.failNextAcknowledgement();
            EncodedEventMessage message = sampleMessage("contract-ambiguous-ack");
            assertThrows(Exception.class, () -> fixture.publisher().publishAndAwaitAcknowledgement(message));
        }
    }

    @Test
    void retryingAnAmbiguousPublishRetainsTheSameDurableMessageKey() throws Exception {
        try (PublisherFixture fixture = createFixture()) {
            EncodedEventMessage message = sampleMessage("contract-stable-retry-key");
            fixture.failNextAcknowledgement();
            assertThrows(Exception.class, () -> fixture.publisher().publishAndAwaitAcknowledgement(message));
            fixture.publisher().publishAndAwaitAcknowledgement(message);
            assertTrue(fixture.isAcknowledged(message.messageKey()));
            assertEquals(List.of(message.messageKey(), message.messageKey()), fixture.acceptedMessageKeys());
        }
    }

    public interface PublisherFixture extends AutoCloseable {
        AcknowledgedMessagePublisher publisher();
        void failNextAcknowledgement() throws Exception;
        boolean isAcknowledged(String messageKey) throws Exception;
        List<String> acceptedMessageKeys() throws Exception;
        @Override void close() throws Exception;
    }
}

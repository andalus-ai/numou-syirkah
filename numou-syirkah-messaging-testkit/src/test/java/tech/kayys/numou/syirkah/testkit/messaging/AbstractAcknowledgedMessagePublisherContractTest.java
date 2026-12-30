package tech.kayys.numou.syirkah.testkit.messaging;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.StandardCharsets;
import java.util.List;

import org.junit.jupiter.api.Test;

import tech.kayys.numou.syirkah.application.outbox.transport.EncodedEventMessage;
import tech.kayys.numou.syirkah.application.outbox.transport.OutboxTransportPublisher.AcknowledgedMessagePublisher;

/**
 * Reusable JUnit 5 contract suite for a provider's acknowledged producer adapter.
 * A successful call must mean broker acknowledgement was observed, not merely
 * that bytes were handed to a local client buffer.
 */
public abstract class AbstractAcknowledgedMessagePublisherContractTest {
    protected abstract PublisherFixture createFixture() throws Exception;

    protected EncodedEventMessage sampleMessage(String key) {
        return new EncodedEventMessage(key, "application/json", "ContractEvent", 2,
                ("{\"eventId\":\"" + key + "\"}").getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void successfulPublishReturnsOnlyAfterBrokerAcknowledgement() throws Exception {
        try (PublisherFixture fixture = createFixture()) {
            EncodedEventMessage message = sampleMessage("contract-message-key");
            fixture.publisher().publishAndAwaitAcknowledgement(message);
            assertTrue(fixture.isAcknowledged(message.messageKey()),
                    "publisher must not return successfully before broker acknowledgement");
            assertEquals(List.of(message.messageKey()), fixture.acceptedMessageKeys());
        }
    }

    @Test
    void acknowledgementFailureIsPropagatedRatherThanReportedAsSuccess() throws Exception {
        try (PublisherFixture fixture = createFixture()) {
            fixture.failNextAcknowledgement();
            EncodedEventMessage message = sampleMessage("contract-ambiguous-ack");
            assertThrows(Exception.class,
                    () -> fixture.publisher().publishAndAwaitAcknowledgement(message),
                    "missing broker acknowledgement must not be reported as successful");
        }
    }

    @Test
    void retryingAnAmbiguousPublishRetainsTheSameDurableMessageKey() throws Exception {
        try (PublisherFixture fixture = createFixture()) {
            EncodedEventMessage message = sampleMessage("contract-stable-retry-key");
            fixture.failNextAcknowledgement();
            assertThrows(Exception.class,
                    () -> fixture.publisher().publishAndAwaitAcknowledgement(message));
            fixture.publisher().publishAndAwaitAcknowledgement(message);
            assertTrue(fixture.isAcknowledged(message.messageKey()),
                    "the successful retry must eventually observe broker acknowledgement");
            assertEquals(List.of(message.messageKey(), message.messageKey()),
                    fixture.acceptedMessageKeys(),
                    "retry must preserve the durable event ID as the broker message key");
        }
    }

    public interface PublisherFixture extends AutoCloseable {
        AcknowledgedMessagePublisher publisher();
        void failNextAcknowledgement() throws Exception;
        boolean isAcknowledged(String messageKey) throws Exception;
        /** All broker-accepted keys in publication order, including an ambiguous first attempt. */
        List<String> acceptedMessageKeys() throws Exception;
        @Override void close() throws Exception;
    }
}

package tech.kayys.numou.syirkah.application.outbox.transport;

import java.util.Objects;

import tech.kayys.numou.syirkah.application.outbox.OutboxDispatchPort;
import tech.kayys.numou.syirkah.application.outbox.OutboxDispatcher;

/**
 * Adapts claimed outbox records to an encoded broker-neutral transport
 * message. The transport port must return only after broker acknowledgement.
 */
public final class OutboxTransportPublisher implements OutboxDispatcher.EventPublisher {
    private final EventCodec codec;
    private final AcknowledgedMessagePublisher publisher;

    public OutboxTransportPublisher(EventCodec codec, AcknowledgedMessagePublisher publisher) {
        this.codec = Objects.requireNonNull(codec, "codec");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
    }

    @Override
    public void publish(OutboxDispatchPort.ClaimedEvent event) throws Exception {
        EventEnvelope envelope = EventEnvelope.from(event);
        EncodedEventMessage encoded = codec.encode(envelope);
        if (encoded == null) throw new IllegalStateException("event codec returned null");
        if (!event.eventId().equals(encoded.messageKey())) {
            throw new IllegalStateException("encoded message key must equal the durable event ID");
        }
        if (!event.eventType().equals(encoded.eventType())
                || event.schemaVersion() != encoded.schemaVersion()) {
            throw new IllegalStateException("encoded message type/version must match the outbox event");
        }
        publisher.publishAndAwaitAcknowledgement(encoded.withEnvelope(envelope));
    }

    @FunctionalInterface
    public interface AcknowledgedMessagePublisher {
        /** Complete only after broker acknowledgement; retry with the same durable event ID. */
        void publishAndAwaitAcknowledgement(EncodedEventMessage message) throws Exception;
    }
}

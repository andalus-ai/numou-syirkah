package tech.kayys.numou.syirkah.application.outbox.transport;

/**
 * Explicit schema-aware serialization boundary.
 *
 * Implementations must select a codec by the stable eventType and
 * schemaVersion pair, reject unsupported versions, and must not serialize
 * arbitrary Java objects or use class names as wire contracts.
 */
@FunctionalInterface
public interface EventCodec {
    EncodedEventMessage encode(EventEnvelope envelope) throws EventEncodingException;

    final class EventEncodingException extends Exception {
        public EventEncodingException(String message) { super(message); }
        public EventEncodingException(String message, Throwable cause) { super(message, cause); }
    }
}

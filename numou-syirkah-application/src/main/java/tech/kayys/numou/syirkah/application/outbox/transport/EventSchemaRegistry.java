package tech.kayys.numou.syirkah.application.outbox.transport;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Explicit allow-list of event writer schemas accepted by this consumer.
 * Compatibility is opt-in: register each supported writer version and its
 * validator/normalizer. No implicit "latest version" or class-name fallback.
 */
public final class EventSchemaRegistry {
    private final Map<SchemaKey, RegisteredSchema> schemas;

    private EventSchemaRegistry(Map<SchemaKey, RegisteredSchema> schemas) {
        this.schemas = Collections.unmodifiableMap(new HashMap<>(schemas));
    }

    public static Builder builder() { return new Builder(); }

    public ValidatedEvent validate(ReceivedEvent event) throws SchemaValidationException {
        Objects.requireNonNull(event, "event");
        SchemaKey key = new SchemaKey(event.eventType(), event.schemaVersion());
        RegisteredSchema schema = schemas.get(key);
        if (schema == null) {
            throw new UnsupportedEventSchemaException(event.eventType(), event.schemaVersion());
        }
        if (!schema.contentType().equals(event.contentType())) {
            throw new SchemaValidationException("Unexpected content type for " + key
                    + ": expected " + schema.contentType() + " but received " + event.contentType());
        }
        byte[] body = event.body();
        try {
            schema.validator().validate(body);
        } catch (SchemaValidationException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new SchemaValidationException("Payload validation failed for " + key, failure);
        }
        return new ValidatedEvent(event);
    }

    public record SchemaKey(String eventType, int schemaVersion) {
        public SchemaKey {
            Objects.requireNonNull(eventType, "eventType");
            if (eventType.isBlank() || schemaVersion < 1) {
                throw new IllegalArgumentException("eventType must be nonblank and schemaVersion positive");
            }
        }
    }

    public record ValidatedEvent(ReceivedEvent event) {
        public ValidatedEvent { Objects.requireNonNull(event, "event"); }
    }

    @FunctionalInterface
    public interface PayloadValidator {
        /** Validate the registered wire schema; do not instantiate arbitrary classes. */
        void validate(byte[] body) throws Exception;
    }

    private record RegisteredSchema(String contentType, PayloadValidator validator) {}

    public static final class Builder {
        private final Map<SchemaKey, RegisteredSchema> schemas = new HashMap<>();

        public Builder register(String eventType, int schemaVersion, String contentType,
                                PayloadValidator validator) {
            SchemaKey key = new SchemaKey(eventType, schemaVersion);
            Objects.requireNonNull(contentType, "contentType");
            if (contentType.isBlank()) throw new IllegalArgumentException("contentType must not be blank");
            Objects.requireNonNull(validator, "validator");
            if (schemas.putIfAbsent(key, new RegisteredSchema(contentType, validator)) != null) {
                throw new IllegalArgumentException("Duplicate event schema registration: " + key);
            }
            return this;
        }

        public EventSchemaRegistry build() {
            if (schemas.isEmpty()) throw new IllegalStateException("At least one event schema must be registered");
            return new EventSchemaRegistry(schemas);
        }
    }

    public static class SchemaValidationException extends Exception {
        public SchemaValidationException(String message) { super(message); }
        public SchemaValidationException(String message, Throwable cause) { super(message, cause); }
    }

    public static final class UnsupportedEventSchemaException extends SchemaValidationException {
        public UnsupportedEventSchemaException(String eventType, int schemaVersion) {
            super("Unsupported event schema: " + eventType + " v" + schemaVersion);
        }
    }
}

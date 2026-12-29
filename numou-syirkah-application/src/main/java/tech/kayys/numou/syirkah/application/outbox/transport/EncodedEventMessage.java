package tech.kayys.numou.syirkah.application.outbox.transport;

import java.util.Objects;

/** Immutable broker-neutral message produced by an explicit event codec. */
public final class EncodedEventMessage {
    private final String messageKey;
    private final String contentType;
    private final String eventType;
    private final int schemaVersion;
    private final byte[] body;

    public EncodedEventMessage(String messageKey, String contentType, String eventType,
                               int schemaVersion, byte[] body) {
        this.messageKey = required(messageKey, "messageKey");
        this.contentType = required(contentType, "contentType");
        this.eventType = required(eventType, "eventType");
        if (schemaVersion < 1) throw new IllegalArgumentException("schemaVersion must be positive");
        this.schemaVersion = schemaVersion;
        this.body = Objects.requireNonNull(body, "body").clone();
        if (this.body.length == 0) throw new IllegalArgumentException("body must not be empty");
    }

    public String messageKey() { return messageKey; }
    public String contentType() { return contentType; }
    public String eventType() { return eventType; }
    public int schemaVersion() { return schemaVersion; }
    public byte[] body() { return body.clone(); }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}

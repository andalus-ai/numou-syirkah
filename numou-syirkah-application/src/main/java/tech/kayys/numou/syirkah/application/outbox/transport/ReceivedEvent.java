package tech.kayys.numou.syirkah.application.outbox.transport;

import java.time.Instant;
import java.util.Objects;

/** Immutable event metadata and bytes received from a broker adapter. */
public final class ReceivedEvent {
    private final String eventId;
    private final String tenantId;
    private final String companyId;
    private final String aggregateType;
    private final String aggregateId;
    private final long aggregateSequence;
    private final String eventType;
    private final int schemaVersion;
    private final Instant occurredAt;
    private final String contentType;
    private final byte[] body;

    public ReceivedEvent(String eventId, String tenantId, String companyId,
                         String aggregateType, String aggregateId, long aggregateSequence,
                         String eventType, int schemaVersion, Instant occurredAt,
                         String contentType, byte[] body) {
        this.eventId = required(eventId, "eventId");
        this.tenantId = required(tenantId, "tenantId");
        this.companyId = required(companyId, "companyId");
        this.aggregateType = required(aggregateType, "aggregateType");
        this.aggregateId = required(aggregateId, "aggregateId");
        this.eventType = required(eventType, "eventType");
        this.contentType = required(contentType, "contentType");
        if (aggregateSequence < 1 || schemaVersion < 1) {
            throw new IllegalArgumentException("aggregateSequence and schemaVersion must be positive");
        }
        this.aggregateSequence = aggregateSequence;
        this.schemaVersion = schemaVersion;
        this.occurredAt = Objects.requireNonNull(occurredAt, "occurredAt");
        this.body = Objects.requireNonNull(body, "body").clone();
        if (this.body.length == 0) throw new IllegalArgumentException("body must not be empty");
    }

    public String eventId() { return eventId; }
    public String tenantId() { return tenantId; }
    public String companyId() { return companyId; }
    public String aggregateType() { return aggregateType; }
    public String aggregateId() { return aggregateId; }
    public long aggregateSequence() { return aggregateSequence; }
    public String eventType() { return eventType; }
    public int schemaVersion() { return schemaVersion; }
    public Instant occurredAt() { return occurredAt; }
    public String contentType() { return contentType; }
    public byte[] body() { return body.clone(); }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}

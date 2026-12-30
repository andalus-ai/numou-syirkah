package tech.kayys.numou.syirkah.application.outbox.transport;

import java.time.Instant;
import java.util.Objects;

/** Immutable broker-neutral message produced by an explicit event codec. */
public final class EncodedEventMessage {
    private final String messageKey;
    private final String tenantId;
    private final String companyId;
    private final String aggregateType;
    private final String aggregateId;
    private final long aggregateSequence;
    private final Instant occurredAt;
    private final String contentType;
    private final String eventType;
    private final int schemaVersion;
    private final byte[] body;

    /** Compatibility constructor; OutboxTransportPublisher enriches it from the durable envelope. */
    public EncodedEventMessage(String messageKey, String contentType, String eventType,
                               int schemaVersion, byte[] body) {
        this(messageKey, null, null, null, null, 0, null,
                contentType, eventType, schemaVersion, body);
    }

    public EncodedEventMessage(String messageKey, String tenantId, String companyId,
                               String aggregateType, String aggregateId, long aggregateSequence,
                               Instant occurredAt, String contentType, String eventType,
                               int schemaVersion, byte[] body) {
        this.messageKey = required(messageKey, "messageKey");
        this.tenantId = optional(tenantId);
        this.companyId = optional(companyId);
        this.aggregateType = optional(aggregateType);
        this.aggregateId = optional(aggregateId);
        this.occurredAt = occurredAt;
        if (aggregateSequence < 0 || (aggregateSequence == 0 && aggregateId != null)) {
            throw new IllegalArgumentException("aggregateSequence must be positive when aggregate metadata is supplied");
        }
        this.aggregateSequence = aggregateSequence;
        this.contentType = required(contentType, "contentType");
        this.eventType = required(eventType, "eventType");
        if (schemaVersion < 1) throw new IllegalArgumentException("schemaVersion must be positive");
        this.schemaVersion = schemaVersion;
        this.body = Objects.requireNonNull(body, "body").clone();
        if (this.body.length == 0) throw new IllegalArgumentException("body must not be empty");
    }

    /** Attach durable metadata without changing the codec-produced payload bytes. */
    public EncodedEventMessage withEnvelope(EventEnvelope envelope) {
        Objects.requireNonNull(envelope, "envelope");
        if (!messageKey.equals(envelope.eventId()) || !eventType.equals(envelope.eventType())
                || schemaVersion != envelope.schemaVersion()) {
            throw new IllegalArgumentException("message identity and schema must match the event envelope");
        }
        boolean hasAnyMetadata = tenantId != null || companyId != null || aggregateType != null
                || aggregateId != null || aggregateSequence > 0 || occurredAt != null;
        if (hasAnyMetadata && (!hasCompleteEventMetadata()
                || !tenantId.equals(envelope.tenantId())
                || !companyId.equals(envelope.companyId())
                || !aggregateType.equals(envelope.aggregateType())
                || !aggregateId.equals(envelope.aggregateId())
                || aggregateSequence != envelope.aggregateSequence()
                || !occurredAt.equals(envelope.occurredAt()))) {
            throw new IllegalArgumentException("encoded message metadata must match the durable event envelope");
        }
        return new EncodedEventMessage(messageKey, envelope.tenantId(), envelope.companyId(),
                envelope.aggregateType(), envelope.aggregateId(), envelope.aggregateSequence(),
                envelope.occurredAt(), contentType, eventType, schemaVersion, body);
    }

    public String messageKey() { return messageKey; }
    public String tenantId() { return tenantId; }
    public String companyId() { return companyId; }
    public String aggregateType() { return aggregateType; }
    public String aggregateId() { return aggregateId; }
    public long aggregateSequence() { return aggregateSequence; }
    public Instant occurredAt() { return occurredAt; }
    public String contentType() { return contentType; }
    public String eventType() { return eventType; }
    public int schemaVersion() { return schemaVersion; }
    public byte[] body() { return body.clone(); }

    public boolean hasCompleteEventMetadata() {
        return tenantId != null && companyId != null && aggregateType != null && aggregateId != null
                && aggregateSequence > 0 && occurredAt != null;
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }

    private static String optional(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}

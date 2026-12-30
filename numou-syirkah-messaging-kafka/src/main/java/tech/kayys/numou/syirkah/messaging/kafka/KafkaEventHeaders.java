package tech.kayys.numou.syirkah.messaging.kafka;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Objects;

import org.apache.kafka.common.header.Headers;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.clients.consumer.ConsumerRecord;

import tech.kayys.numou.syirkah.application.outbox.transport.EncodedEventMessage;
import tech.kayys.numou.syirkah.application.outbox.transport.ReceivedEvent;

/** Canonical Kafka header mapping for the broker-neutral event envelope. */
final class KafkaEventHeaders {
    static final String CONTENT_TYPE = "numou-content-type";
    static final String EVENT_TYPE = "numou-event-type";
    static final String SCHEMA_VERSION = "numou-schema-version";
    static final String TENANT_ID = "numou-tenant-id";
    static final String COMPANY_ID = "numou-company-id";
    static final String AGGREGATE_TYPE = "numou-aggregate-type";
    static final String AGGREGATE_ID = "numou-aggregate-id";
    static final String AGGREGATE_SEQUENCE = "numou-aggregate-sequence";
    static final String OCCURRED_AT = "numou-occurred-at";
    static final String QUARANTINE_REASON = "numou-quarantine-reason";
    static final String QUARANTINE_FAILURE = "numou-quarantine-failure";
    static final String ORIGINAL_TOPIC = "numou-original-topic";
    static final String ORIGINAL_PARTITION = "numou-original-partition";
    static final String ORIGINAL_OFFSET = "numou-original-offset";

    private KafkaEventHeaders() { }

    static RecordHeaders from(EncodedEventMessage message) {
        if (!message.hasCompleteEventMetadata()) {
            throw new IllegalArgumentException("Kafka publication requires complete durable envelope metadata");
        }
        RecordHeaders headers = new RecordHeaders();
        add(headers, CONTENT_TYPE, message.contentType());
        add(headers, EVENT_TYPE, message.eventType());
        add(headers, SCHEMA_VERSION, Integer.toString(message.schemaVersion()));
        add(headers, TENANT_ID, message.tenantId());
        add(headers, COMPANY_ID, message.companyId());
        add(headers, AGGREGATE_TYPE, message.aggregateType());
        add(headers, AGGREGATE_ID, message.aggregateId());
        add(headers, AGGREGATE_SEQUENCE, Long.toString(message.aggregateSequence()));
        add(headers, OCCURRED_AT, message.occurredAt().toString());
        return headers;
    }

    static ReceivedEvent toEvent(ConsumerRecord<String, byte[]> record, TrustedTenantCompanyScope scope) {
        Objects.requireNonNull(record, "record");
        Objects.requireNonNull(scope, "scope");
        if (record.key() == null || record.key().isBlank()) {
            throw new IllegalArgumentException("Kafka record key must contain the durable event ID");
        }
        return new ReceivedEvent(record.key(), scope.tenantId(), scope.companyId(),
                required(record, AGGREGATE_TYPE), required(record, AGGREGATE_ID),
                Long.parseLong(required(record, AGGREGATE_SEQUENCE)),
                required(record, EVENT_TYPE), Integer.parseInt(required(record, SCHEMA_VERSION)),
                Instant.parse(required(record, OCCURRED_AT)), required(record, CONTENT_TYPE),
                Objects.requireNonNull(record.value(), "Kafka record value"));
    }

    static String required(ConsumerRecord<?, ?> record, String name) {
        var header = record.headers().lastHeader(name);
        if (header == null || header.value() == null) {
            throw new IllegalArgumentException("missing Kafka event header: " + name);
        }
        String value = new String(header.value(), StandardCharsets.UTF_8);
        if (value.isBlank()) throw new IllegalArgumentException("blank Kafka event header: " + name);
        return value;
    }

    static void add(Headers headers, String name, String value) {
        headers.add(name, value.getBytes(StandardCharsets.UTF_8));
    }
}

# Numou Syirkah — Apache Kafka adapter

This optional adapter implements the broker-neutral producer and consumer SPIs from
`numou-syirkah-application`. Kafka classes do not leak into domain or application
modules.

## Components

- `KafkaAcknowledgedMessagePublisher`: publishes keyed byte messages and waits for
  broker acknowledgement. Its factory enforces `acks=all` and producer idempotence.
  A timeout is ambiguous and must be retried with the same event ID.
- `KafkaConsumerEventSource`: manual-commit consumer adapter. It commits only after
  caller acknowledgement; retry seeks the original offset; quarantine publishes to
  the configured dead-letter topic and waits for acknowledgement before committing
  the source offset.
- `TrustedTenantCompanyScopeResolver`: required security seam for mapping a broker
  record to tenant/company context. Never authorize from plain message headers.

The adapter allows one outstanding delivery per consumer instance. This preserves
ordered offset commits for the sequential application consumer runtime. Scale
through partitions and multiple consumer instances.

## Kafka record contract

The Kafka key is the durable event ID. Headers carry content type, event type,
schema version, tenant/company IDs, aggregate type/ID/sequence and occurrence
time. The payload remains the exact schema-versioned byte array produced by the
application codec.

Quarantine copies the original key, payload and headers to the configured DLQ,
adding reason and original topic/partition/offset. The DLQ publish is awaited
before source offset commit. A crash between DLQ acknowledgement and source
commit can duplicate the DLQ record; downstream tooling must deduplicate by
event ID and original topic/partition/offset.

## Configuration

Use the static factories to configure producer and consumer clients. Supply
bootstrap, TLS/SASL and credentials through Kafka properties. Factories override
serializers/deserializers and reliability-critical settings (producer
`acks=all`, idempotence, consumer auto-commit disabled and `read_committed`
isolation).

Provision topics and DLQs before enabling the adapter. Configure stable consumer
group IDs, ACLs, TLS/SASL, retention, replication factor, minimum in-sync
replicas, and DLQ permissions in deployment infrastructure.

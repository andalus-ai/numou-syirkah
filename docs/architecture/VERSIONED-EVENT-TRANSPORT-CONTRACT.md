# Versioned Event Transport Contract

## Responsibility

The application module defines the stable boundary between durable outbox records and a deployment-selected message broker. It does not select Kafka, RabbitMQ, NATS, a cloud queue, or a serialization library.

The transport path is:

1. PostgreSQL claims an outbox record and assigns a lease token.
2. `EventEnvelope` maps the durable event identity and metadata into an explicit transport contract.
3. A deployment-provided `EventCodec` selects a schema by the pair `eventType + schemaVersion` and returns an `EncodedEventMessage`.
4. `AcknowledgedMessagePublisher` sends the encoded bytes and returns only after broker acknowledgement.
5. The existing dispatcher acknowledges the outbox lease in PostgreSQL.

## Wire identity and compatibility

- The durable `eventId` is the message key and remains unchanged across retries and redelivery.
- Event type and schema version are explicit metadata; Java package/class names are not wire identifiers.
- Codecs must support only explicitly registered event type/version pairs and reject unsupported schemas before publishing.
- The codec must not deserialize arbitrary Java classes or infer a schema from a class name.
- The encoded event type and schema version must exactly match the claimed outbox record.
- The current outbox record does not carry correlation or causation identifiers. Do not fabricate them in the transport adapter; add them to the durable event contract and migration before exposing them.

## Acknowledgement and retry semantics

The publisher contract is synchronous by design: it completes only after the broker confirms acceptance. A thrown exception or timeout is treated as a failed attempt by the dispatcher.

A timeout is inherently ambiguous: the broker may have accepted the message even though the producer did not receive its acknowledgement. The dispatcher will retry using the same durable event ID. This can produce duplicate broker messages and is expected under at-least-once delivery. Consumers must deduplicate using the event ID through the transactional inbox or an equivalent durable idempotency mechanism.

A provider adapter should:
- configure bounded publish/acknowledgement timeouts;
- preserve the message key exactly;
- surface broker rejection and timeout as exceptions;
- never report success merely because a send was queued in a local client buffer;
- avoid retrying with a newly generated event ID;
- expose provider-specific telemetry outside the application/domain modules.

## Lease sizing

The maximum broker acknowledgement timeout plus codec and local processing overhead must fit within the outbox lease duration with operational margin. If provider publish latency cannot be bounded below the lease, implement lease renewal/fencing in the persistence contract before enabling that deployment. Do not assume a local worker timeout alone extends a PostgreSQL lease.

## Security and tenancy

The envelope carries tenant and company scope as explicit metadata. Provider adapters must preserve these values and must not use them as unbounded metric labels. Authorization and tenant isolation remain enforced by the persistence and consumer boundaries; a broker header is not an authorization decision.

## Provider conformance tests

Every concrete provider adapter should verify:
- exact byte/body and content-type preservation;
- event ID used unchanged as message key;
- acknowledgement awaited before returning;
- broker rejection and timeout propagate as failures;
- timeout followed by retry may duplicate delivery but never changes event identity;
- schema type/version are preserved;
- consumer inbox deduplication makes duplicate delivery safe.

No provider-specific dependency is introduced by this contract.


## Consumer schema validation

The application module also provides `ReceivedEvent` and an immutable
`EventSchemaRegistry`. Broker adapters map trusted transport headers and
message bytes into a `ReceivedEvent`; the consumer resolves the exact
`eventType + schemaVersion` registration and checks content type before
payload validation.

Compatibility is explicit, not inferred. A consumer that supports writer
versions 1 and 2 registers both versions, each with its own validator (and,
where needed, a version-specific normalization step in the consumer
composition). An unregistered event type/version or content type is rejected
before the handler runs. Do not silently treat an unknown future version as
the latest known schema.

Recommended processing order:

1. Authenticate the broker delivery and map its trusted tenant/company and
   event metadata into `ReceivedEvent`.
2. Validate exact event type, writer schema version, content type and payload.
3. Pass the validated event ID and scope to the existing transactional inbox.
4. Perform consumer business writes using the same transaction as the inbox
   insert; commit both together.
5. Acknowledge the broker delivery only after the inbox transaction commits.

The schema registry is not an authorization system. Tenant/company headers
must be bound to authenticated transport context, and the inbox must continue
to enforce database tenant isolation. Unsupported schemas should be routed
to an operational quarantine/dead-letter path by the broker adapter; they
must not be acknowledged as successfully processed.

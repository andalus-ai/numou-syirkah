# Outbox-to-Inbox End-to-End Verification

The PostgreSQL integration suite now exercises the complete broker-neutral event path:

1. A durable row is inserted into `syirkah_outbox` under tenant/company scope.
2. `JdbcOutboxDispatchPort` claims the row using the production lease and ordering query.
3. `OutboxDispatcher` invokes `OutboxTransportPublisher`.
4. An explicit test codec encodes the event envelope; the in-memory acknowledged transport adapter represents the broker boundary.
5. The consumer source reconstructs an immutable `ReceivedEvent`.
6. `ConsumerRuntime` validates the exact event type/version/content type.
7. `JdbcConsumerEventProcessor` uses `JdbcInboxPort` to atomically persist deduplication and the projection effect.
8. The first acknowledgement is deliberately made ambiguous. The same message is redelivered, the inbox returns DUPLICATE, and the second acknowledgement succeeds.

The test asserts the outbox reaches PUBLISHED, the inbox has exactly one row, and the business projection has exactly one effect.

## What this proves

- Producer outbox claim and lease acknowledgement work with the real PostgreSQL adapter.
- Transport metadata preserves durable event identity, tenant/company scope, aggregate ordering metadata, event type and schema version.
- Consumer schema validation is applied before processing.
- Business projection writes share the inbox transaction.
- A crash/acknowledgement ambiguity after commit is recovered by redelivery and inbox deduplication.
- No broker or serializer dependency is required by the framework.

## What remains provider-specific

The in-memory acknowledged transport in this test is a deterministic broker substitute. A production provider adapter still needs to map broker delivery guarantees, durable acknowledgement, retry/defer, quarantine, authentication and tenant context into the broker-neutral SPIs. The test does not claim interoperability with Kafka, RabbitMQ, NATS or another broker.

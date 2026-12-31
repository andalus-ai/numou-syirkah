# Consumer Runtime and Failure Recovery

The application module provides a broker-neutral pull runtime. Provider adapters implement
`ConsumerEventSource` and map authenticated transport metadata into `ReceivedEvent`.
The runtime validates the exact event type/version/content type through
`EventSchemaRegistry`, then delegates application processing to
`ConsumerEventProcessor`.

## Transaction and acknowledgement contract

A `ConsumerEventProcessor` implementation must use the existing transactional inbox.
The inbox insert and every durable business effect must commit in one transaction before
the processor returns. The application contract deliberately exposes neither JDBC
connections nor broker-specific types. A JDBC composition adapter may bind the existing
`JdbcInboxPort.TransactionalHandler` to the application's persistence operations; it
must not move inbox ownership or create a second deduplication store.

The runtime acknowledges only after the processor returns. An inbox duplicate is a
successful no-op and is acknowledged. If the process crashes after database commit but
before broker acknowledgement, the broker may redeliver; the inbox must return DUPLICATE
and prevent repeating business effects.

## Failure policy

- Unknown event type/version, content-type mismatch and invalid schema are permanent
  validation failures and are sent to quarantine.
- Unknown exceptions are retryable by default. This avoids dropping a delivery when a
  database, network or provider failure may be transient.
- Applications may inject a classifier for domain-specific permanent failures.
- Quarantine must be durable before the provider adapter reports success. If quarantine
  persistence fails, the runtime requests retry instead.
- Retry preserves the original durable event ID. Do not generate a replacement ID.
- An acknowledgement failure after business commit is safe only because the inbox
  deduplicates a subsequent delivery.

Provider adapters must implement `quarantine` as a durable move/copy with provider-
appropriate acknowledgement semantics. They must never acknowledge a poison message
before quarantine persistence succeeds.

## Lifecycle and operations

One runtime instance represents one consumer identity and one source subscription.
It has a one-shot NEW/RUNNING/STOPPING/STOPPED lifecycle, fixed-delay polling,
non-overlapping cycles, bounded batch size, graceful shutdown and a process-local
health snapshot. Run separate instances for independently configured subscriptions.
The source's receive timeout should be shorter than the shutdown timeout.

Observer hooks are dependency-free and should map to bounded metric dimensions:
consumer identity, outcome and cycle duration. Do not use event IDs, tenant IDs,
aggregate IDs or exception messages as metric labels. Health snapshots are local
process state, not a distributed lease or proof that a broker subscription is healthy.

The module introduces no Kafka, RabbitMQ, NATS, database driver, metrics SDK or
serialization framework dependency. Deployment code supplies provider adapters,
subscription registration, transaction-aware processor composition and telemetry.

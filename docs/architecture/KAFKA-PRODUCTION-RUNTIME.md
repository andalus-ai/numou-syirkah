# Kafka Production Runtime Composition

## Decision

The optional `numou-syirkah-messaging-runtime` module is the deployment
composition boundary for the concrete Kafka adapter and PostgreSQL persistence
adapters. It wires existing application ports and lifecycle components without
introducing Kafka/JDBC dependencies into domain or application modules.

## Runtime graph

```text
PostgreSQL outbox
  -> JdbcOutboxDispatchPort
  -> OutboxDispatcher
  -> OutboxTransportPublisher + EventCodec
  -> KafkaAcknowledgedMessagePublisher
  -> Kafka topic

Kafka topic
  -> KafkaConsumerEventSource
  -> ConsumerRuntime + EventSchemaRegistry
  -> JdbcConsumerEventProcessor
  -> JdbcInboxPort + business handler (same JDBC transaction)
  -> Kafka offset acknowledgement
```

The composition owns the lifecycle of Kafka producer/consumer clients and
both application workers. It starts the consumer first, then starts outbox
publishing. Shutdown stops consumer polling, stops outbox polling, then closes
Kafka clients. The runtime exposes separate outbox and consumer health
snapshots and accepts dependency-free observer hooks.

## Scope and tenancy

One runtime configuration is bound to exactly one tenant/company pair for
outbox claims. The consumer's trusted scope resolver must derive the tenant and
company from authenticated claims or trusted deployment routing. Do not treat
untrusted Kafka headers as authority. Use a separate runtime/group identity
for each independently isolated consumer deployment unless a deliberate
multi-tenant routing architecture is implemented.

## Transaction and delivery guarantees

- Outbox publication is at-least-once. A broker acknowledgement followed by
  failed PostgreSQL publication acknowledgement may produce a duplicate.
- The consumer handler executes on the same JDBC connection/transaction as
  the inbox insert. The Kafka offset is acknowledged only after that processor
  returns successfully.
- A crash after database commit and before Kafka offset commit causes
  redelivery; the inbox suppresses duplicate business effects.
- Kafka DLQ publication and source offset commit are separate operations, so a
  crash can duplicate the DLQ record.
- No distributed transaction is claimed between Kafka and PostgreSQL.

## Operational constraints

Provide Kafka bootstrap, TLS/SASL and credential properties through the
deployment configuration/secret manager. Configure stable consumer group IDs,
topic replication, retention and `min.insync.replicas`. The outbox lease must
exceed broker acknowledgement timeout plus serialization, scheduling and
network overhead. The configuration validates the basic lease/acknowledgement
timeout relationship; production sizing still requires observed latency
headroom.

The module intentionally does not bundle a framework, telemetry SDK, secret
manager, topic provisioner or deployment-specific authorization implementation.

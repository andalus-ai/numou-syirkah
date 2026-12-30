# Kafka Messaging Runtime

Production lifecycle composition for the broker-neutral Syirkah event contracts,
the Apache Kafka provider, and PostgreSQL persistence adapters.

## Scope

This module wires, but does not replace, the underlying ports and adapters:

- PostgreSQL outbox claims and acknowledgements via `JdbcOutboxDispatchPort`;
- broker-neutral `OutboxDispatcher` and `OutboxWorker`;
- Kafka acknowledged producer via `KafkaAcknowledgedMessagePublisher`;
- broker-neutral `ConsumerRuntime` and Kafka manual-commit source;
- PostgreSQL transactional inbox and business writes via `JdbcConsumerEventProcessor`.

The domain and application modules remain free of Kafka and JDBC dependencies.
This is an optional deployment composition module.

## Construction

Create a `KafkaSyirkahRuntimeConfig` for exactly one tenant/company scope,
then call `KafkaSyirkahRuntime.create(...)` with:

- the application's PostgreSQL `DataSource`;
- an explicitly configured `EventCodec` and `EventSchemaRegistry`;
- a trusted `TrustedTenantCompanyScopeResolver`;
- a JDBC event handler that performs all business writes using the supplied
  transaction connection;
- a `Clock` and optional observer implementations.

Call `start()` once and close the runtime during application shutdown.
The runtime starts the consumer before the outbox publisher and shuts down in
reverse order. Health snapshots are exposed separately for producer and
consumer operations.

## Deployment requirements

- Supply `bootstrap.servers`, TLS/SASL settings and credentials through the
  deployment's secret/configuration system. Do not commit credentials.
- Configure a unique stable Kafka `group.id` per logical consumer deployment.
- The scope resolver must validate trusted routing or authenticated claims.
  Kafka headers alone are untrusted and are not authorization.
- Use a PostgreSQL application role subject to forced tenant/company RLS.
- Provision the source and quarantine topics with appropriate replication and
  retention. Pair producer `acks=all` with suitable `min.insync.replicas`.
- Keep the outbox lease longer than the Kafka acknowledgement timeout plus
  codec, scheduling and network overhead. The configuration rejects a lease
  that is not longer than the acknowledgement timeout; operations must add
  sufficient headroom for real workload latency.
- Run one runtime instance per tenant/company scope. Scale with additional
  scoped instances and Kafka partitions, not by sharing one consumer across
  tenants without an explicit trusted routing model.
- Consumer database effects must commit before the Kafka source offset is
  acknowledged. The transactional inbox prevents duplicate effects after
  redelivery; Kafka and PostgreSQL do not share a distributed transaction.
- DLQ publication and source offset commit are not atomic. DLQ duplicates are
  possible after a crash; retain original event identity and source coordinates
  for downstream deduplication.

The runtime is not a substitute for deployment-level authentication,
authorization, secret rotation, topic provisioning, readiness orchestration,
or metrics export.

# Apache Kafka Messaging Adapter

## Ownership

`numou-syirkah-messaging-kafka` is an optional infrastructure adapter. It
depends inward on `numou-syirkah-application`; domain and application modules
do not depend on Kafka or its client library. Other transports remain possible
without changing Syirkah business contracts.

## Producer guarantees

The adapter uses the durable outbox event ID as the Kafka record key and waits
for the Kafka send future to complete within a bounded acknowledgement timeout.
The factory forces `acks=all` and `enable.idempotence=true`. A timeout is
ambiguous: the broker may have accepted the record. The outbox dispatcher must
retry the same event ID; duplicate publication remains possible and is handled
by the transactional consumer inbox.

The transport message carries durable event metadata in addition to its opaque
encoded body. `OutboxTransportPublisher` enriches codec output from the claimed
`EventEnvelope` before calling the broker adapter. Kafka does not parse or
reinterpret application payload bytes.

## Consumer guarantees

Auto-commit is disabled and read isolation is `read_committed`. A delivery is
committed only after the consumer runtime has completed the transactional inbox
and business effects. Retry seeks the same partition offset; delayed retry
pauses that partition until the retry time. One outstanding delivery per
consumer instance prevents committing later offsets ahead of unresolved work.

Quarantine publishes the original key, payload and headers to a configured DLQ
and waits for broker acknowledgement before committing the source offset. This
is not a cross-topic atomic transaction. A crash after DLQ acknowledgement and
before source commit may duplicate the DLQ record. The DLQ record preserves
event identity and original topic/partition/offset so operational tooling can
deduplicate and explicitly replay it.

## Tenant and company trust

Kafka headers are caller-controlled message data. The adapter requires a
`TrustedTenantCompanyScopeResolver`; production implementations must validate
a signed producer claim, trusted topic/partition routing, or equivalent
authenticated mapping. The resolver's returned tenant/company scope—not
unverified headers—is used to construct `ReceivedEvent`. Database RLS and
application authorization remain mandatory.

## Operational constraints

- Provision topics and DLQs before enabling the adapter.
- Use replication factor and `min.insync.replicas` consistent with durability;
  `acks=all` alone does not make a single-replica topic durable.
- Configure bounded request, delivery, poll and shutdown timeouts.
- Set outbox lease duration above worst-case codec plus broker acknowledgement
  latency, or implement lease renewal/fencing before production use.
- Use stable consumer group IDs, explicit ACLs, TLS/SASL and controlled DLQ access.
- Monitor producer errors, acknowledgement latency, consumer lag, retry rate,
  DLQ growth and rebalance frequency without high-cardinality tenant labels.

## Compatibility

Kafka is an optional adapter, not the canonical event contract. Header names
and schema metadata are transport mapping. Event payload bytes and schema
versions remain owned by the explicit application codec and schema registry.
Unknown schemas must be quarantined, not coerced to a latest version.

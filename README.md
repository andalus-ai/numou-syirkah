# Numou Syirkah

Numou Syirkah is the domain capability for Sharia-specific partnership agreements and their economic lifecycle. It is designed for use by Syirkah Preneur, Syirkah.com / BOSS and other Numou consumers without imposing Syirkah semantics on conventional business capabilities.

**Current state:** executable framework-neutral domain/application foundation with a PostgreSQL JDBC transaction adapter. The adapter serializes tenant/company/idempotency-key requests using transaction-scoped PostgreSQL advisory locks, performs idempotency lookup after acquiring the lock, and persists movements, application, idempotency and outbox on one connection. PostgreSQL Testcontainers coverage exercises concurrent replay, conflicting key reuse, transaction rollback and tenant/company RLS isolation. Durable outbox dispatch, consumer inbox processing, broker-neutral worker lifecycles, Kafka provider adapters and an optional Kafka/PostgreSQL runtime composition are now present. Production evidence-reader wiring and runtime database-role hardening remain deployment/integration work; CI evidence for each active PR is tracked separately.

## Current modules

- `numou-syirkah-domain`: immutable calculation artifact, deterministic content hashing and allocation invariants.
- `numou-syirkah-application`: application command/port and `ApplyCalculationSnapshotService`, orchestrating trusted context, transaction-bound agreement/approval verification, party membership, idempotency, partner movements, application record and outbox event.
- `numou-syirkah-persistence-jdbc`: PostgreSQL JDBC transaction adapter, schema migrations, transaction-bound evidence-reader SPI and PostgreSQL Testcontainers integration tests.
- `numou-syirkah-messaging-testkit`: reusable JUnit 5 producer/consumer adapter conformance suites.
- `numou-syirkah-messaging-kafka`: optional Apache Kafka producer/consumer adapter with manual offset acknowledgement and DLQ routing.
- `numou-syirkah-messaging-runtime`: optional production composition for Kafka, PostgreSQL outbox/inbox and worker lifecycles.

The `TransactionPort` contract requires idempotency serialization/lookup, agreement/approval reads, movement writes, application persistence and outbox enqueueing to share one durable transaction. The JDBC adapter acquires a transaction-scoped advisory lock before idempotency lookup and exposes a `TransactionalEvidenceReader` SPI receiving the same connection; the composition layer supplies tenant-scoped locking/version checks.

CI: [Maven verification workflow](.github/workflows/maven-verify.yml) installs the canonical Numou shared parent from Core and runs the complete current reactor on pushed branches and pull requests.

The current Maven version is deliberately `0.2.0-SNAPSHOT` to avoid colliding with the existing `0.1.0-SNAPSHOT` Syirkah artifacts still built from `andalus-ai/numou-finance`. Do not publish or switch consumers until artifact coordinates, source ownership and migration sequencing are agreed.

## Ownership

Syirkah owns:
- versioned Syirkah agreement/akad terms and effective lifecycle;
- agreement-specific participant roles and contribution terms, using canonical Party references;
- profit/loss allocation under the approved agreement and applicable policy version;
- immutable calculation snapshots and evidence provenance;
- partner capital subledger and append-only movements;
- distribution entitlements, liability decisions, corrections and liquidation history;
- coordination of approval and Sharia review evidence.

Syirkah does not own:
- canonical person, organization or Party identity;
- generic partnership/collaboration lifecycle;
- general-ledger accounts, journal posting or accounting periods;
- payment rails, wallet or external cash transfer execution;
- generic business close orchestration;
- universal Sharia policy or scholarly rulings.

## Integration owners

- `numou-identity`: canonical Party references.
- `numou-partnership`: generic multi-party participation and collaboration.
- `numou-sharia`: optional, versioned Sharia policy profiles and qualified review contracts.
- `numou-finance`: general ledger, journal posting, accounting periods, payment execution and settlement rails.
- `numou-business-closing`: generic close-period orchestration.
- `numou-core`: tenancy, shared primitives, trusted execution context and platform contracts.

## Start here

1. Read [AGENTS.md](AGENTS.md) before contributing.
2. Read [Syirkah Capability Architecture](docs/architecture/SYIRKAH-CAPABILITY-ARCHITECTURE.md).
3. Read [Canonical Calculation Application Contract](docs/architecture/CALCULATION-APPLICATION-CONTRACT.md).
4. Read [Finance Source Migration Inventory](docs/architecture/FINANCE-SOURCE-MIGRATION-INVENTORY.md).
5. Read [JDBC Transaction Adapter](docs/architecture/JDBC-TRANSACTION-ADAPTER.md) and [PostgreSQL Persistence Baseline](docs/architecture/POSTGRESQL-PERSISTENCE-BASELINE.md).
6. Do not copy the two Finance source implementations unchanged or delete their source modules before migration acceptance.

## Durable event delivery

The JDBC persistence adapter includes a broker-neutral outbox dispatcher and consumer inbox. Calculation application writes the event to the outbox in the same transaction as the application and partner movements. Workers claim tenant/company-scoped batches using PostgreSQL `FOR UPDATE SKIP LOCKED`, lease tokens and aggregate-sequence ordering. Expired leases can be reclaimed; stale workers cannot acknowledge a reclaimed lease.

The dispatcher publishes through an application-owned publisher port and then acknowledges delivery. This is **at-least-once** delivery: a process crash after broker acknowledgement but before database acknowledgement can cause a republish. Consumers should use `JdbcInboxPort.processOnce` and execute their durable effects on the supplied connection so inbox deduplication and those effects commit atomically.

Migration `V003__syirkah_outbox_delivery.sql` adds retry scheduling, delivery states, lease metadata, dead-letter state and the tenant-scoped inbox. A dead event blocks later events for the same aggregate sequence until an operator resolves/replays it; this preserves per-aggregate ordering.

## Outbox worker runtime

The application module includes a JDK-only `OutboxWorker` lifecycle for fixed-delay polling, graceful shutdown, non-overlapping cycles and a health snapshot. `OutboxWorkerObserver` provides a broker/framework-neutral seam for metrics and tracing adapters. The deployment layer supplies the broker publisher, tenant/company-scoped configuration and telemetry implementation. See [Outbox Worker Runtime and Operations](docs/architecture/OUTBOX-WORKER-RUNTIME.md) for configuration, alerting and low-cardinality metric guidance.

## Versioned event transport

The application layer now defines an explicit event envelope, schema-aware codec SPI and acknowledged-message publisher boundary. Provider implementations select their own broker and serialization format; the durable event ID remains the message key across retries. See [Versioned Event Transport Contract](docs/architecture/VERSIONED-EVENT-TRANSPORT-CONTRACT.md).

Consumer integrations can validate incoming event type, writer schema version, content type and payload using the explicit `EventSchemaRegistry` before invoking the transactional inbox. Older writer versions are accepted only when individually registered. See [Versioned Event Transport Contract](docs/architecture/VERSIONED-EVENT-TRANSPORT-CONTRACT.md).

The broker-neutral consumer runtime provides lifecycle management, schema validation, inbox-aware processing, retry classification, durable quarantine boundaries and health/observer hooks. See [Consumer Runtime and Failure Recovery](docs/architecture/CONSUMER-RUNTIME-AND-FAILURE-RECOVERY.md).

The JDBC persistence adapter composes consumer processing with the transactional inbox so deduplication and business writes share one PostgreSQL transaction. See [Consumer Runtime and Failure Recovery](docs/architecture/CONSUMER-RUNTIME-AND-FAILURE-RECOVERY.md).

## Apache Kafka adapter

The optional `numou-syirkah-messaging-kafka` module provides acknowledged Kafka publishing, manual-commit consumer delivery, retry and dead-letter routing. It is isolated from domain/application dependencies. See [Kafka Messaging Adapter](docs/architecture/KAFKA-MESSAGING-ADAPTER.md) and the [adapter module README](numou-syirkah-messaging-kafka/README.md).

## Kafka production runtime

The optional `numou-syirkah-messaging-runtime` module composes the Kafka provider with PostgreSQL outbox and transactional inbox adapters. It owns producer and consumer lifecycle, per-tenant/company worker configuration, shutdown ordering and health snapshots. See [Kafka Production Runtime Composition](docs/architecture/KAFKA-PRODUCTION-RUNTIME.md) and the [runtime module README](numou-syirkah-messaging-runtime/README.md).


## Distribution liability recognition

Partner profit entitlement, retained profit, recognized distribution liability and cash settlement are separate economic facts. The application module provides a distribution-recognition use case; the JDBC adapter appends payable recognition and retained-profit allocation atomically against their source entitlement, with idempotency, sequence control and outbox persistence. A mandatory transaction-bound approval gate must validate the current Governance decision before a new recognition is committed. See [Partner Distribution Liability Recognition](docs/architecture/PARTNER-DISTRIBUTION-LIABILITY-RECOGNITION.md). This stage does not post Finance journals or execute payments.

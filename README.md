# Numou Syirkah

Numou Syirkah is the domain capability for Sharia-specific partnership agreements and their economic lifecycle. It is designed for use by Syirkah Preneur, Syirkah.com / BOSS and other Numou consumers without imposing Syirkah semantics on conventional business capabilities.

**Current state:** executable framework-neutral domain/application foundation plus an initial PostgreSQL JDBC transaction adapter. The application service validates trusted tenant/company/actor context, immutable calculation hashes, locked agreement revision and participant membership, approval evidence, idempotency, partner movements, application records and outbox events. The JDBC adapter persists movements, application, idempotency and outbox on one connection, accepts transaction-bound agreement/approval evidence readers, and serializes same-key requests with a transaction-scoped PostgreSQL advisory lock. PostgreSQL integration tests, durable outbox dispatch and production runtime wiring remain outstanding. The original domain/application baseline passed [CI run 52457268001](https://github.com/andalus-ai/numou-syirkah/actions/runs/52457268001); this adapter PR's CI result has not yet been reported.

## Current modules

- `numou-syirkah-domain`: immutable calculation artifact, deterministic content hashing and allocation invariants.
- `numou-syirkah-application`: application command/port and `ApplyCalculationSnapshotService`, orchestrating trusted context, transaction-bound agreement/approval verification, party membership, idempotency, partner movements, application record and outbox event.
- `numou-syirkah-persistence-jdbc`: initial PostgreSQL JDBC transaction adapter and schema migrations; not yet a complete deployable adapter without owner-provided evidence readers and production integration tests.

The `TransactionPort` contract requires idempotency lookup, agreement/approval reads, movement writes, application persistence and outbox enqueueing to share one durable transaction. The JDBC adapter exposes `AgreementReader` and `ApprovalReader` SPIs that receive the same connection; the composition layer must implement them using tenant-scoped locking/version checks.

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
6. Read [Syirkah and Finance Ownership and Extraction](docs/architecture/SYIRKAH-FINANCE-OWNERSHIP-AND-EXTRACTION.md) before moving legacy source or data.
7. Do not copy the two Finance source implementations unchanged or delete their source modules before migration acceptance.

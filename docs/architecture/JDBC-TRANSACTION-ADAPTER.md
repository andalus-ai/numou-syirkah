# JDBC Transaction Adapter

The `numou-syirkah-persistence-jdbc` module contains a framework-neutral
PostgreSQL `DataSource` adapter for the application `TransactionPort`.

## Transaction behavior

- One JDBC connection and one database transaction cover tenant scope,
  idempotency lookup, agreement and approval locking/validation, partner
  movement inserts, application record, idempotency record and outbox insert.
- Tenant and company scope are installed with transaction-local PostgreSQL
  `set_config(..., true)` before protected table access.
- `findIdempotency` takes a transaction-scoped PostgreSQL advisory lock over a
  length-prefixed tenant/company/key tuple before reading the idempotency row.
  Concurrent requests with the same key therefore serialize: the later
  transaction observes the committed winner and returns replay/conflict before
  creating movements. A hash collision can only cause extra serialization.
- Agreement and approval readers receive the same transaction-bound
  `Connection`. Implementations must use tenant/company predicates and
  `SELECT ... FOR UPDATE` (or an equivalent immutable version check).
- Agreement aggregate sequence allocation uses an atomic
  `INSERT .. ON CONFLICT .. DO UPDATE .. RETURNING` row, avoiding
  `MAX(sequence)+1` races.
- The movement-to-application foreign key is deferred because the current
  application service appends movements before writing the application header.
- The outbox event is persisted as JSONB in the same commit as movements and
  application state. No broker delivery is implied by this commit.

## Reader contracts

The adapter constructor requires an `AgreementReader` and an
`ApprovalReader`. Both receive the active JDBC connection and the verified
tenant/company scope. They are deliberately SPIs rather than hard-coded table
queries: agreement and approval records are owned by their respective
capabilities and must not be duplicated in the Syirkah schema.

A reader must not acquire another connection, use a different transaction,
or omit the tenant/company predicate. It must return the immutable agreement
revision's complete participant Party set and authoritative approval evidence.

## Remaining production gates

- Translate a concurrent idempotency-key uniqueness loser into a canonical
  replay/conflict result rather than requiring the caller to retry manually.
- Add PostgreSQL integration tests for migration execution, rollback,
  same-key serialization/replay/conflict, cross-tenant/company RLS denial,
  movement exactness, and outbox atomicity/retry.
- Verify runtime database roles are not table owners and do not have
  `BYPASSRLS`; migrations must run under a separate owner role.
- Add a durable outbox dispatcher with retry/backoff and consumer deduplication.

The adapter does not create Finance journals or execute payments. Finance
posting/payment requests remain separate public application contracts.

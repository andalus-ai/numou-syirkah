# JDBC Transaction Adapter

The \`numou-syirkah-persistence-jdbc\` module provides a framework-neutral
PostgreSQL \`DataSource\` adapter for the calculation application
\`TransactionPort\`.

## Transaction behavior

- One JDBC connection and one transaction cover tenant scope, idempotency
  serialization and lookup, agreement/approval locking, partner movement
  inserts, application record, idempotency record and outbox insert.
- Tenant/company scope is installed with transaction-local PostgreSQL
  \`set_config(..., true)\` before protected access.
- Agreement and approval readers receive the same connection and scope.
  Implementations must use tenant/company predicates and row locks or immutable
  version checks. They must not acquire another connection.
- An advisory transaction lock is acquired for the canonical tenant/company/
  idempotency-key tuple before the idempotency lookup. The lock remains held
  through commit or rollback. A concurrent request with the same key therefore
  performs its lookup after the winning transaction commits and returns the
  existing application or a fingerprint conflict instead of attempting a
  duplicate write.
- Agreement aggregate sequence allocation uses an atomic
  \`INSERT .. ON CONFLICT .. DO UPDATE .. RETURNING\` row.
- The movement-to-application foreign key is deferred because the application
  service appends movements before writing the application header.
- The outbox event is persisted as JSONB in the same commit as movements and
  application state. This does not imply broker delivery.

## Reader contracts

The adapter requires a \`TransactionalEvidenceReader\`. Both methods receive
the active JDBC connection and verified tenant/company scope. The composition
layer supplies readers backed by the canonical agreement and approval owners;
this module does not create duplicate agreement, identity or approval tables.

Readers must:
- Include tenant and company predicates even when RLS is enabled.
- Lock the authoritative agreement revision and approval evidence, or verify
  immutable version identifiers in the same transaction.
- Return the full participant Party set for the locked agreement revision.
- Never open another connection or perform an unscoped fallback read.

## Verification

The persistence module includes PostgreSQL Testcontainers integration tests
covering concurrent same-key application, same-key/different-request conflict,
transaction rollback of movement and sequence writes, and tenant/company RLS
isolation. The Maven verification workflow runs these tests on GitHub-hosted
Ubuntu runners with Docker available.

## Remaining production gates

- Add an outbox dispatcher with retry/backoff, lease/claim semantics and
  consumer deduplication.
- Verify least-privilege runtime database roles are not table owners and do
  not have \`BYPASSRLS\`; migrations must run under a separate owner role.
- Wire the transaction-bound evidence readers to the canonical agreement and
  approval persistence contracts.
- Add operational metrics, tracing and dead-letter/replay procedures.

The adapter does not create Finance journals or execute payments. Finance
posting/payment requests remain separate public application contracts.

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
transaction rollback of movement and sequence writes, competing outbox claims,
lease expiry and fencing, retry/dead-letter/replay, consumer inbox deduplication,
handler rollback, and tenant/company RLS isolation. The Maven verification workflow runs these tests on GitHub-hosted
Ubuntu runners with Docker available.

## Remaining production gates

- Integrate the outbox dispatcher with the deployment's broker publisher and
  provision operational metrics, alerting and dead-letter review procedures.
- Verify least-privilege runtime database roles are not table owners and do
  not have \`BYPASSRLS\`; migrations must run under a separate owner role.
- Wire the transaction-bound evidence readers to the canonical agreement and
  approval persistence contracts.
- Add operational metrics, tracing and dead-letter/replay procedures.

The adapter does not create Finance journals or execute payments. Finance
posting/payment requests remain separate public application contracts.


## Durable outbox delivery

Migration `V003__syirkah_outbox_delivery.sql` adds explicit delivery states
(`PENDING`, `IN_FLIGHT`, `PUBLISHED`, `DEAD`), retry scheduling, lease
ownership/token/expiry and a tenant/company-scoped consumer inbox.

`JdbcOutboxDispatchPort` claims batches with `FOR UPDATE SKIP LOCKED`.
Claiming is scoped to one tenant/company and preserves aggregate ordering: an
event is not claimable while an earlier sequence for that aggregate is not
published. Expired leases can be reclaimed. Each claim receives a new fencing
token, and publish/failure acknowledgements are accepted only from the current
unexpired lease owner. Database time is used for lease fencing.

`OutboxDispatcher` is independent of any broker. Its publisher contract must
return only after broker acknowledgement. The dispatcher then marks the event
published. This is at-least-once delivery, not exactly-once delivery: a crash
between broker acknowledgement and database acknowledgement may republish the
same event ID. Consumers use `JdbcInboxPort.processOnce`; the handler must
perform its durable business writes on the supplied JDBC connection, making
inbox insertion and consumer effects one local transaction.

Failures are rescheduled with capped exponential backoff. Once the configured
attempt limit is reached, the event becomes `DEAD`. Dead events intentionally
block later events in that aggregate until an explicit operational replay or
resolution policy is applied; the adapter does not silently skip sequence gaps.


Dead-letter replay is an explicit operator action. The adapter only requeues
an event currently in `DEAD`, resets its per-replay attempt counter, preserves
the lifetime attempt count, and writes an append-only replay audit record with
actor, reason, previous error and timestamp. Replayed events retain their event
ID so consumer inbox deduplication remains effective.

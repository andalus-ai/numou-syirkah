# PostgreSQL Persistence Baseline

**Status:** Initial schema, JDBC transaction adapter and PostgreSQL Testcontainers
integration coverage are implemented. Production composition and outbox delivery
remain outstanding.

## Scope

This migration persists immutable application provenance, partner movements,
tenant/company-scoped idempotency and transactional outbox records. It does not
own general-ledger journals, payment execution, agreement authoring or approval
workflow records.

## Migration

- \`V001__syirkah_application.sql\`: application, partner movement, idempotency
  and outbox tables with tenant/company RLS policies.
- \`V002__syirkah_agreement_sequence.sql\`: concurrency-safe agreement sequence
  row and deferred movement-to-application foreign key.

Important constraints:
- Application identity is unique by tenant, company, agreement, calculation
  and hash.
- Agreement aggregate sequence is unique within tenant/company/agreement.
- A party receives at most one movement per application.
- Idempotency keys are unique within tenant/company and retain the semantic
  request fingerprint.
- Outbox aggregate sequence is unique for ordered, deduplicated dispatch.
- Tenant/company identifiers remain opaque strings.

## Transaction and concurrency contract

The JDBC adapter performs these operations on one connection and one database
transaction:

1. Set transaction-local \`app.tenant_id\` and \`app.company_id\` before
   accessing RLS-protected tables.
2. Acquire a PostgreSQL transaction-scoped advisory lock for the canonical
   tenant/company/idempotency-key tuple.
3. Read the idempotency record after acquiring the lock. A concurrent request
   with the same key waits for the first transaction, then observes its
   committed result and returns either the original application or a
   fingerprint conflict.
4. Validate agreement revision, policy and participant membership using
   transaction-bound evidence readers.
5. Validate approval state, reviewer authority, exact calculation hash and
   policy version under the same transaction.
6. Append partner movements, application record, idempotency record and outbox
   event.
7. Commit once; on any exception, roll back every write.

Advisory-lock hash collisions only serialize unrelated requests; they do not
weaken correctness. The unique idempotency primary key remains the final
database integrity constraint.

## RLS operational requirements

RLS is defense in depth, not a replacement for application authorization:

- The runtime database role must not own protected tables and must not have
  \`BYPASSRLS\`.
- Use transaction-local \`set_config('app.tenant_id', ..., true)\` and
  \`set_config('app.company_id', ..., true)\`.
- Never use session-scoped tenant settings with pooled connections.
- Migrations run under a separate owner role.
- Integration tests force RLS on application and evidence tables to exercise
  tenant/company visibility even when the test connection owns the tables.

## Integration test coverage

The PostgreSQL Testcontainers suite applies all three migrations to a clean
PostgreSQL 16 database and verifies:

- Concurrent identical requests produce exactly one application, one set of
  partner movements, one idempotency record and one outbox event; the other
  caller receives the canonical replay.
- Reusing a key with a different request fingerprint returns conflict without
  additional writes.
- Rollback removes movement and sequence writes together.
- RLS hides agreement and application rows from another tenant/company scope.

The tests run as part of the Maven verification workflow on GitHub-hosted
Ubuntu runners with Docker available.

## Canonical agreement and approval integration

The application service invokes agreement and approval reads through the
transaction-bound \`Work\` interface. The JDBC module exposes
\`JdbcTransactionPort.TransactionalEvidenceReader\` as the integration seam
for the canonical agreement and approval owners.

Readers receive the active JDBC connection plus trusted tenant/company scope.
They must query only within that scope, lock the applicable agreement revision
and approval evidence (or use immutable versioned rows with equivalent
concurrency guarantees), return the exact participant Party set, and never
open another connection or perform an unscoped fallback read.

No agreement or approval schema is invented in this module. Concrete readers
are supplied by the composition layer once the canonical owning modules expose
stable persistence contracts.

## Remaining production gates

- Wire the transaction-bound evidence reader to canonical agreement and
  approval persistence contracts.
- Use a least-privilege runtime database role that is not table owner and does
  not have \`BYPASSRLS\`; migrations use a separate owner role.
- Integrate a broker publisher in the composition/deployment layer and add
  operational metrics, alerting and dead-letter review procedures.
- Add operational metrics, tracing and replay procedures.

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

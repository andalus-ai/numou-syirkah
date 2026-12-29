# JDBC Transaction Adapter

The numou-syirkah-persistence-jdbc module now contains a framework-neutral
PostgreSQL DataSource adapter for the existing TransactionPort.

## Transaction behavior

- One JDBC connection and one database transaction cover idempotency lookup,
  partner movement inserts, application record, idempotency record and outbox
  insert.
- Tenant and company scope are installed with transaction-local PostgreSQL
  set_config(..., true) before protected table access.
- Agreement aggregate sequence allocation uses an atomic INSERT .. ON CONFLICT
  .. DO UPDATE .. RETURNING row, avoiding MAX(sequence)+1 races.
- The movement-to-application foreign key is deferred because the current
  application service calls appendPartnerMovements before recordApplication.
- The outbox event is persisted as JSONB in the same commit as movements and
  application state. No broker delivery is implied by this commit.

## Deliberate limitations

The current application service resolves agreement and approval evidence via
separate ports. This JDBC adapter does not pretend those reads share the JDBC
transaction. Before production use, provide transaction-bound implementations
(or evolve the application port so the transaction work object owns those
reads) and enforce immutable revision/approval checks against the same
transaction snapshot.

PostgreSQL uniqueness constraints arbitrate concurrent idempotency-key claims;
the current application API does not yet translate a losing concurrent insert
into a replay result. The losing transaction rolls back and must be retried by
the caller after reading the winning idempotency record. A subsequent hardening
step should make this translation intrinsic to the application service.

The adapter intentionally does not create Finance journals or payments.
Finance posting/payment requests remain separate public application contracts.

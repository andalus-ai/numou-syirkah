# PostgreSQL Persistence Baseline

**Status:** Initial schema and JDBC transaction adapter implemented; PostgreSQL integration tests and production wiring remain pending.

## Scope

This migration persists immutable application provenance, partner movements, tenant/company-scoped idempotency and transactional outbox records. It does not own general-ledger journals, payment execution, agreement authoring or approval workflow records.

## Migration

Path: numou-syirkah-persistence-jdbc/src/main/resources/db/migration/V001__syirkah_application.sql

Important constraints:
- Application identity is unique by tenant, company, agreement, calculation and hash.
- Agreement aggregate sequence is unique within tenant/company/agreement.
- A party receives at most one movement per application.
- Idempotency keys are unique within tenant/company and retain the semantic request fingerprint.
- Outbox aggregate sequence is unique for ordered, deduplicated dispatch.
- Tenant/company identifiers remain opaque strings to avoid coupling to one identity representation.

## Transaction contract

The JDBC adapter must perform these operations on one connection and one database transaction:
1. Set transaction-local app.tenant_id and app.company_id before accessing RLS-protected tables.
2. Read the tenant/company-scoped idempotency record before writes; the primary-key insert is the final concurrency arbiter when concurrent requests race.
3. Validate agreement revision, period applicability and party membership against the immutable agreement revision, using a lock or version predicate that prevents a check/write race.
4. Validate approval state, reviewer authority, exact calculation hash and policy version under the same transaction or an equivalent immutable/versioned evidence contract.
5. Append partner movements, application record, idempotency record and outbox event.
6. Commit once; on any exception, roll back every write.

The application service resolves agreement and approval evidence through the transaction-bound Work interface. JDBC reader implementations must use the same connection supplied by the adapter.

## RLS operational requirements

RLS is defense in depth, not a replacement for application authorization:
- The runtime database role must not own protected tables and must not have BYPASSRLS.
- Use transaction-local set_config('app.tenant_id', ..., true) and set_config('app.company_id', ..., true).
- Never use session-scoped tenant settings with pooled connections.
- Migrations run under a separate owner role.
- Integration tests must prove cross-tenant and cross-company reads/writes are denied.

## Required integration tests

- Migration applies to a clean PostgreSQL database.
- Rollback removes application, movements, idempotency and outbox together.
- Concurrent identical requests produce one application.
- Same key with a different fingerprint returns conflict.
- Duplicate application identity is rejected.
- Tenants cannot observe or mutate each other's rows.
- Invalid party/revision or revoked approval produces no side effects.
- Outbox retry does not duplicate the logical event.
- Movement amounts preserve exact snapshot decimal scale.

No production-readiness claim is made until the JDBC adapter and these PostgreSQL tests pass.

## Canonical agreement and approval integration

The application service invokes `findAgreementForUpdate` and `findApprovalForUpdate` through the transaction-bound `Work` interface. The JDBC module exposes `JdbcTransactionPort.AgreementReader` and `JdbcTransactionPort.ApprovalReader` as integration seams for the canonical agreement and approval owners.

The reader receives the active JDBC connection plus trusted tenant/company scope. Implementations must:
- query only within that tenant/company;
- lock the applicable agreement revision and approval evidence (or use immutable versioned rows with equivalent concurrency guarantees);
- return the exact party membership for the referenced agreement revision;
- reject missing, revoked, superseded or unauthorized evidence;
- never open another connection or read through a non-transactional service client.

No agreement or approval schema is invented in this module. Concrete readers are supplied by the composition layer once the canonical owning modules expose stable persistence contracts. Until those readers and PostgreSQL integration tests are in place, the JDBC transaction port is not a complete deployable application adapter.

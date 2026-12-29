# PostgreSQL Persistence Baseline

**Status:** Initial schema baseline; adapter and PostgreSQL integration tests remain pending.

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
2. Claim the idempotency key; the primary-key insert is the final concurrency arbiter.
3. Validate agreement revision, period applicability and party membership against the immutable agreement revision, using a lock or version predicate that prevents a check/write race.
4. Validate approval state, reviewer authority, exact calculation hash and policy version under the same transaction or an equivalent immutable/versioned evidence contract.
5. Append partner movements, application record, idempotency record and outbox event.
6. Commit once; on any exception, roll back every write.

The current application service ports must be wired to this transaction context. An adapter must not claim atomic agreement/approval validation while those lookups execute on unrelated connections.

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

# Syirkah Capability Architecture

**Status:** Executable domain/application foundation, PostgreSQL JDBC transaction adapter and PostgreSQL Testcontainers coverage for idempotency concurrency, rollback and tenant/company RLS. Production evidence-reader composition and outbox dispatch remain outstanding.  
**Canonical repository:** `andalus-ai/numou-syirkah`  
**Source implementations:** transitional modules in `andalus-ai/numou-finance`, inventoried in [Finance Source Migration Inventory](FINANCE-SOURCE-MIGRATION-INVENTORY.md).

## 1. Purpose

Numou Syirkah models Sharia-specific partnership arrangements and their economic lifecycle. It serves Syirkah Preneur, Syirkah.com / BOSS and other products as a reusable capability.

A Syirkah is not merely a generic partnership record, accounting journal, business workspace or payment. It is an agreement-bound economic relationship whose terms, capital, allocation, partner entitlements, review decisions and historical results must remain reproducible.

The capability is not a microservice requirement. It must work in a modular monolith and through distributed APIs/events without changing its domain semantics.

## 2. Bounded-context ownership

| Concern | Canonical owner | Syirkah interaction |
|---|---|---|
| Person, organization and Party identity | Identity | Store opaque, stable Party references; never copy identity master data |
| Generic multi-party relationship and collaboration | Partnership | Reference participation and collaboration records; do not recreate generic membership lifecycle |
| Syirkah agreement and akad lifecycle | Syirkah | Own Syirkah-specific terms, revisions, contributions, roles and effective periods |
| Sharia policy profiles and qualified review | Sharia | Resolve applicable policy and retain policy/version/reviewer/evidence references |
| Partner capital and profit/loss subledger | Syirkah | Own append-only Syirkah-specific movements and partner positions |
| General ledger, journals and fiscal periods | Finance | Request posting through public Accounting application contracts |
| Payment execution and wallet | Finance | Request payment/settlement execution; store external payment references and reconciliation status |
| Generic business closing | Business Closing | Consume close period/cut-off state; provide calculation and partner settlement evidence |
| Documents/evidence storage | Document | Store immutable document references, not binary storage or duplicate document identity |
| Tenant lifecycle and trusted context | Core | Consume tenant/context contracts; do not create a new tenant registry |

## 3. Core domain model candidates

These are aggregate candidates for source reconciliation, not a mandate to create one class per noun. Split aggregates only where independent invariants and transaction boundaries justify them.

### 3.1 SyirkahAgreement

Owns the agreement identity and lifecycle:

- tenant and business/company scope;
- stable agreement ID and external references;
- Syirkah structure/type and effective period;
- immutable, sequential agreement/akad revisions;
- participant Party references and agreement-specific roles;
- contribution terms and valuation evidence;
- profit-sharing terms and approved loss policy references;
- signing/acceptance evidence and approval provenance;
- status transitions, suspension, termination and closure.

A person may have different roles in different agreements. Roles are scoped to the agreement and revision, never global identity roles.

### 3.2 AgreementRevision

Each approved revision is immutable and effective-dated. It records:

- revision number and effective-from/until;
- complete frozen terms or a canonical content hash plus retrievable evidence;
- currency/precision and rounding policy;
- policy ID/version and applicability result;
- approver, approval reference, timestamps and evidence;
- superseded revision linkage.

A change to participants, capital, nisbah, policy or effective dates creates a new revision; it does not rewrite a historical agreement.

### 3.3 SyirkahCalculationSnapshot

An immutable result artifact pins:

- agreement ID and revision;
- business close period and source-data cut-off;
- currency, scale, rounding method and calculation algorithm version;
- revenue/cost/result inputs or trusted source references;
- verified capital positions where loss allocation requires them;
- loss classification and independent decision evidence where applicable;
- policy ID/version and approval reference;
- per-Party allocation lines;
- evidence references, calculation ID and content hash;
- result state: profit, loss, break-even, policy review required or responsibility review required.

A calculation is not a journal, receivable, approved distribution or completed payment.

### 3.4 PartnerCapitalSubledger

Owns append-only Syirkah-specific movements such as contributions, capital return, capital impairment/restoration, retained profit, profit entitlement, distribution, liability recognition and liability settlement.

- Partner positions are derived from movements; do not maintain a second mutable balance authority.
- Every movement has tenant/agreement/Party scope, sequence, source reference, idempotency identity and audit provenance.
- Corrections append linked reversal/adjustment movements; never rewrite historical movements.
- Integrity checks must detect missing, duplicated, reordered or tampered movements.
- The subledger is not the general ledger. Accounting journals are posted through Finance.

### 3.5 Distribution and partner settlement

Keep separate states for:

1. calculated entitlement;
2. policy/contract approval;
3. distribution decision;
4. Finance journal posting;
5. payment execution;
6. external settlement confirmation and reconciliation.

A payment failure or partial payment must not mutate the approved calculation. Replays return the canonical result and do not duplicate movements, journals or transfers.

### 3.6 Exit, correction and liquidation

- Partner withdrawal/replacement/death follows the agreement and applicable policy; preserve prior participation and revision history.
- Historical close corrections are explicit, versioned and replayable.
- Liquidation records asset realization evidence, liabilities, distribution order and final partner positions.
- Software records evidence and workflow; it does not determine legal title, lawfulness or a scholarly ruling without an authorized review.

## 4. Sharia policy and human review

Sharia policy is not a universal hard-coded engine.

- Store policy profile ID, version, authority/methodology reference, jurisdiction/applicability, effective period and review evidence.
- A qualified reviewer decision is a separate, attributable record with scope, rationale, evidence, decision type and effective period.
- Unsupported or ambiguous structures fail closed for automatic calculation and enter a review-required state.
- Different scholarly methodologies may coexist as explicit profiles; do not silently convert a configured interpretation into a universal Numou rule.
- The supplied Panduan Syirkah Lengkap is a domain reference, not the sole authority for all rulings.
- No rule may infer that every manager is an employee or that every partner-manager has a salary entitlement/prohibition. Employment, service, agency, expense reimbursement and partner profit entitlement are distinct contractual/accounting relationships and require explicit treatment.

## 5. Generic closing boundary

Business Closing owns period calendars, close orchestration, cut-off, reconciliation coordination, checklist/approval workflow, snapshots and controlled reopening.

Syirkah owns the agreement-specific calculation and partner subledger effects for that close. Finance owns ledger period controls, journal posting and accounting statements.

A Syirkah close snapshot must reference the Business Closing cycle, source cut-off, agreement revision, policy version, calculation hash and Finance journal/payment references. No shared database tables or cross-service ACID assumptions.

## 6. Public contracts and integration

Prefer application ports first; add REST/RPC/event adapters only for real consumers.

Commands/events should carry where applicable:

- tenant and company scope;
- verified actor/principal reference;
- agreement ID and revision;
- source close/result reference;
- command/event ID, schema version, aggregate revision;
- idempotency key, correlation and causation IDs;
- occurred-at timestamp and producer identity.

Dependency direction:

```text
Numou Core / Foundation
  ├── tenancy and trusted execution context
  └── shared Money and neutral primitives

Identity ── Party references
Partnership ── generic participation
Sharia ── optional policy and review contracts
Business Closing ── period/cut-off orchestration

Numou Syirkah
  ├── agreement and revision lifecycle
  ├── policy-bound calculation snapshots
  ├── partner capital subledger
  └── distribution / liability / liquidation decisions
        │
        └── Finance public application contracts
              ├── journal posting / Accounting
              └── payment execution / settlement
```

Finance must not depend on Syirkah private packages. If bidirectional runtime orchestration is needed, place it in a composition adapter outside both domain modules.\n\nThe canonical calculation-to-subledger handoff is specified in [Canonical Calculation Application Contract](CALCULATION-APPLICATION-CONTRACT.md). It defines the immutable snapshot envelope, approval binding, hash validation, exact allocation application, idempotency, correction behavior and legacy bridge deprecation boundary. The legacy raw-business-result bridge is not an approved calculation application contract.

## 7. Persistence and security invariants

- Every tenant-owned aggregate, movement, snapshot and evidence reference is tenant-scoped.
- Company scope is explicit where agreements are company-owned; tenant ID alone is not a substitute.
- Trusted context and authorization are resolved at application boundaries. IDs in a request body are never proof of authorization.
- Use durable idempotency with canonical request fingerprints for every side-effecting command.
- Persist approval, calculation, movement, journal and payment references atomically with the state they govern, or use an explicit outbox/inbox protocol.
- Use optimistic concurrency or aggregate sequencing to prevent concurrent duplicate close/distribution.
- Keep immutable evidence and correction lineage. Retention/deletion must respect legal obligations, shared ownership and dispute holds.
- Never store payment credentials or secrets in Syirkah records.

## 8. Extraction and implementation gates

1. Complete the source mapping in [Finance Source Migration Inventory](FINANCE-SOURCE-MIGRATION-INVENTORY.md).
2. Review and freeze [Canonical Calculation Application Contract](CALCULATION-APPLICATION-CONTRACT.md), including public Finance posting/payment ports.
3. Complete domain/application invariants and unit tests in this repository; the initial calculation-application service now defines the transactional orchestration boundary.
4. Complete production JDBC composition: supply canonical transaction-bound agreement/approval readers, configure least-privilege RLS roles, and verify atomicity, uniqueness, sequencing and tenant isolation in deployment environments.
5. Verify immutable agreement-party membership, then migrate source data and artifacts with tenant/company-aware reconciliation and a rollback plan.
6. Add durable outbox dispatch with retry/claim/consumer deduplication, authorization composition and Finance posting/payment adapters.
7. Add REST/events only after public contracts and security behavior are tested.
8. Run clean Maven builds, unit/property tests, PostgreSQL integration tests, architecture tests and consumer contract tests.
9. Migrate all consumers; only then deprecate/remove the Finance source modules.

Repository creation or documentation does not mean implementation, data migration, publication or production readiness.

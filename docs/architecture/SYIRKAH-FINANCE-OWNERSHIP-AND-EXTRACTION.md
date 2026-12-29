# Syirkah and Finance: Canonical Ownership and Extraction Plan

**Status:** Accepted target architecture; source extraction is not yet complete.
**Scope:** `andalus-ai/numou-syirkah` and legacy Syirkah sources in
`andalus-ai/numou-finance`.

## 1. Decision

`numou-syirkah` is the single canonical owner of Syirkah-specific business
economics and lifecycle. `numou-finance` remains the canonical owner of
accounting and financial infrastructure.

The boundary is:

- **Syirkah decides and records the economic meaning:** agreement terms,
  partner rights/obligations, capital positions, approved profit/loss
  allocation, entitlements, liabilities, corrections and liquidation result.
- **Finance records and executes the financial representation:** ledger
  accounts, journal entries, accounting periods, financial statements,
  receivables/payables accounting, payment instructions/execution, settlement
  rails and bank reconciliation.
- **Business Closing orchestrates generic close periods.** It does not own the
  Syirkah calculation or partner subledger.
- **Governance and Sharia own reusable review/policy capabilities.** Syirkah
  stores references and evidence links, not a second generic governance engine
  or a universal Sharia ruling engine.

No source module or database table is deleted by this decision. Extraction is
a staged migration with compatibility and rollback.

## 2. Capability ownership matrix

| Capability | Canonical owner | Syirkah responsibility / integration |
|---|---|---|
| Syirkah akad and agreement revisions | `numou-syirkah` | Own canonical immutable agreement revision and historical terms |
| Partner-specific Syirkah terms, nisbah and contribution obligations | `numou-syirkah` | Own as agreement terms; reference canonical Party IDs |
| Generic partnership, membership and collaboration | `numou-partnership` | Reference participants; do not duplicate generic membership |
| Profit/loss eligibility and allocation for an akad | `numou-syirkah` | Calculate once against pinned agreement and policy versions |
| Generic Sharia policy profiles and qualified review | `numou-sharia` | Request review; persist policy/review IDs, versions and evidence |
| Capital contributions, returns and partner capital positions | `numou-syirkah` | Own append-only partner subledger and reconciliation |
| Profit retention, partner payable/liability and distribution entitlement | `numou-syirkah` | Own entitlement and disposition state |
| Distribution approval workflow | `numou-governance` | Request/consume decision; enforce Syirkah-specific maker/checker rules |
| Generic close-period orchestration | `numou-business-closing` | Register Syirkah close task and consume period lifecycle |
| Syirkah calculation snapshot and close result | `numou-syirkah` | Own immutable calculation, evidence and correction lineage |
| General ledger, COA, journals and accounting policies | `numou-finance` | Send balanced posting intent; never write Finance tables |
| Accounting periods and financial statements | `numou-finance` | Reference period and consume posted journal/report outcomes |
| Payment execution, bank rails and reconciliation | `numou-finance` | Request settlement and track external execution reference |
| Business assets and asset register | `numou-asset` | Reference asset/liquidation evidence; calculate partner residual entitlement |
| Employee/ajir master data, employment and payroll | `numou-workforce` / Finance payroll capability | Validate Syirkah restrictions and reference employee contract |
| Identity, people, organizations and Party resolution | `numou-identity` | Store stable Party references only |
| Audit, events, tenant and execution context | Numou shared foundations / Governance | Consume canonical platform contracts |

## 3. What remains in numou-finance

Keep these capabilities in Finance, including when their business use case is
Islamic or Syirkah-related:

- chart of accounts, account balances, general ledger and journal lifecycle;
- accounting periods, close locks, accounting adjustments and financial
  statements;
- journal posting APIs, posting validation and accounting policy;
- receivable/payable accounting and settlement accounting;
- payment instructions, payment provider adapters, bank reconciliation and
  cash movement execution;
- generic accounting reports, tax and statutory reporting;
- Sukuk, Zakat and other Islamic Finance capabilities that are not Syirkah
  agreement economics, subject to their own ownership decisions.

Finance may expose an explicitly versioned posting/settlement API. It must not
import `numou-syirkah-domain`, calculate nisbah, own Syirkah partner balances,
or become the authority for akad revisions.

## 4. What moves to numou-syirkah

The legacy source inventory identified two overlapping source families.

### 4.1 From `accounting/accounting-capabilities/numou-accounting-islamic`

Extract Syirkah-only concepts and consolidate them with the ledger model:

- `SyirkahContract` and `SyirkahContractVersion`;
- agreement-specific party terms, contribution terms and contextual roles;
- Syirkah-specific loss classification and policy references;
- `SyirkahCalculationEngine` and immutable `SyirkahCalculationSnapshot`;
- Syirkah allocation lines, calculation provenance and evidence references.

Do not move unrelated Islamic Finance types such as Sukuk and Zakat. Do not
keep a second authoritative agreement or calculation model in Finance after
consumer migration is accepted.

### 4.2 From Finance's `syirkah/` source family

Use this as the richer behavioral source, but reconcile it with the agreement
and calculation model above rather than copying it unchanged:

- Syirkah aggregate and lifecycle state;
- profit/loss allocator and exact apportionment;
- append-only partner movements and capital roll-forward;
- close snapshots, retained profit, distribution entitlements and liabilities;
- correction/reversal and replay of affected close history;
- liquidation and partner residual calculations;
- integrity verification, hash-chain and reconciliation behavior;
- Syirkah-specific application commands and ports;
- persistence, RLS, approval evidence, outbox and REST behavior after
  adaptation to current Numou contracts.

### 4.3 Keep outside Syirkah, or split

- `JournalEntryPostingAdapter`: replace direct internal Finance model coupling
  with a public Finance posting contract and a dedicated integration adapter.
- `SyirkahCloseOrchestrator`: split generic period orchestration to
  `numou-business-closing`; keep Syirkah calculation/application use cases in
  this repository.
- `GovernedSyirkahService`: keep Syirkah-specific governed command semantics,
  but use `numou-governance` for reusable approval requests, maker/checker
  identity and decision evidence.
- `AkadFormationChecker`, lifecycle checks and Syirkah-specific staff/asset
  eligibility checks: keep only the Syirkah-specific rule validation; reference
  `numou-sharia`, `numou-workforce` and `numou-asset` for their canonical
  records.
- CSV/PDF/XLSX rendering and REST DTOs: presentation/API adapters, not domain
  ownership.

## 5. Target module layout

Keep the existing hexagonal direction. The intended growth path is:

| Module | Responsibility |
|---|---|
| `numou-syirkah-domain` | Akad/revision, partner terms, calculation rules, subledger, close/correction/liquidation invariants |
| `numou-syirkah-application` | Use cases and inbound/outbound ports; no Quarkus/JDBC/Finance internals |
| `numou-syirkah-persistence-jdbc` | PostgreSQL repositories, transaction adapter, migrations, RLS and durable outbox storage |
| `numou-syirkah-adapter-finance` | Anti-corruption adapter to Finance's public journal/payment contracts |
| `numou-syirkah-adapter-governance` | Governance request/decision integration |
| `numou-syirkah-adapter-sharia` | Sharia policy/review integration |
| `numou-syirkah-api-rest` | REST resources, request/response DTOs and OpenAPI |
| `numou-syirkah-runtime` (only if needed) | Composition root and deployment wiring; not domain logic |

Do not create all modules as empty shells. Add each when a real adapter or
runtime integration is implemented. Keep the domain and application modules
framework-neutral.

## 6. Financial posting boundary

Syirkah produces a versioned posting intent from an approved business event.
It does not create a Finance journal itself.

A posting intent should carry at least:

- tenant and company scope from trusted execution context;
- Syirkah agreement ID and revision;
- close/calculation ID and immutable content hash;
- partner movement IDs and aggregate sequence;
- currency and exact debit/credit amounts;
- mapped accounting purpose/accounting dimensions or a Finance-owned mapping
  reference;
- idempotency key, correlation/causation IDs and evidence references.

Finance validates account mapping, period openness, balancing, accounting
policy and journal idempotency, then returns a journal reference and posting
status. Syirkah stores the returned reference and does not infer that a
payment occurred merely because a journal posted.

Payment/settlement is a separate contract and state machine. A posted partner
payable is not the same as a paid distribution. Model at least:
`ENTITLED` → `APPROVED` → `POSTED` → `PAYMENT_REQUESTED` →
`SETTLED` (with rejection, reversal and partial settlement states where
supported). Do not collapse approval, journal posting and cash execution.

The adapter must be idempotent and must not create duplicate journals on event
redelivery. Use a transactional outbox from Syirkah and an inbox/idempotency
boundary on the Finance side.

## 7. Legacy source and data migration map

| Legacy source | Target | Migration rule |
|---|---|---|
| `numou-accounting-islamic` Syirkah contract/version | Syirkah agreement/revision | Merge with ledger contract semantics; one authority; preserve every revision |
| Islamic Finance party terms | Syirkah agreement participant terms | Preserve Party IDs and role/term history |
| Islamic Finance calculation snapshot | Syirkah calculation snapshot | Preserve source ID, content hash, algorithm version, policy version and evidence |
| `syirkah_ledger_*` aggregate/movements | Syirkah partner subledger | Preserve movement IDs, sequence, hash chain and replay order |
| Legacy close snapshots and dispositions | Syirkah close/entitlement history | Preserve close ID/hash, period boundaries and retained/distributed amounts |
| Distribution obligations/settlements | Syirkah entitlement + Finance settlement references | Preserve obligation and settlement IDs; do not equate obligation with payment |
| Maker/checker approvals and lifecycle records | Governance evidence + Syirkah references | Preserve maker/checker, decision, timestamp and exact command fingerprint |
| Journal entry IDs | Finance journal references | Verify target journal exists; never regenerate IDs |
| Outbox event IDs and idempotency keys | Syirkah outbox/inbox | Preserve keys and delivery lineage |

The legacy schemas have different tenant/company key formats and distinct
contract/ledger identifiers. Do not merge by table name or regenerate
deterministic UUIDs. Build a versioned crosswalk and a dry-run reconciliation
report before any production data migration.

## 8. Safe extraction sequence

1. Freeze the target agreement/revision and calculation snapshot contracts.
2. Build a source-to-target type and behavior matrix, including all existing
   fiqh rule tests and historic serialized JSON shapes.
3. Port domain behavior with parity/property tests; fail closed on unsupported
   historic terms.
4. Move application use cases and replace direct Finance journal coupling with
   the public posting/settlement port.
5. Port JDBC persistence, RLS, maker-checker evidence, outbox relay and REST
   behavior; verify rollback and tenant isolation.
6. Run a read-only migration dry run with row counts, hash checks, equity
   reconciliation, ID crosswalk and unresolved-record report.
7. Dual-read or shadow-verify; do not dual-write two independent Syirkah
   ledgers.
8. Migrate consumers and deployment wiring, rehearse rollback and retain the
   legacy tables read-only.
9. Decommission Finance-owned Syirkah source and schema only after acceptance,
   data-retention approval and a tested rollback window.

## 9. Explicit non-goals

- No Syirkah calculation, agreement or partner subledger in Finance.
- No general ledger, journal engine, accounting period or payment rail in
  Syirkah.
- No duplicate Party registry, generic governance workflow or universal
  Sharia ruling engine.
- No destructive deletion of Finance source code or data in this extraction
  phase.

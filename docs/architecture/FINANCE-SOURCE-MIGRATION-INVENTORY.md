# Finance Source Migration Inventory

**Date:** 2026-12-28  
**Target:** `andalus-ai/numou-syirkah`  
**Source:** `andalus-ai/numou-finance`  
**Status:** Initial path/POM/schema inspection. No source code or persisted data has been migrated. No builds or tests were run for this inventory.

## 1. Executive summary

The current Finance repository contains two overlapping Syirkah source families:

1. `accounting/accounting-capabilities/numou-accounting-islamic` — versioned Syirkah agreement terms, party terms, loss policy references, financial result and deterministic calculation snapshots.
2. `syirkah/` — a richer partner capital subledger, append-only movements, close snapshots, corrections, liquidation, governance, JDBC persistence, REST API and Accounting journal bridge.

There is also an older Accounting integration surface:

- V10–V13 Syirkah schema migrations;
- generic `SyirkahCloseOperations` and `SyirkahCloseOrchestrator`;
- an in-memory `FinancialCloseService`.

These are not three independent capabilities. They are source material for one canonical Syirkah capability. Do not copy all source families unchanged.

## 2. Source module inventory

| Source path / artifact | Observed responsibility | Target treatment |
|---|---|---|
| `accounting/accounting-capabilities/numou-accounting-islamic` / `numou-accounting-islamic` | Syirkah contract/version and calculation domain types; also other Islamic Finance types | Extract Syirkah-specific agreement/calculation types. Keep non-Syirkah Finance treatments (e.g. Sukuk/Zakat where Finance-owned) in Finance. |
| `accounting/numou-accounting-domain` | Accounting journal/ledger domain; generic close-cycle domain; a small Sharia contract classification | Remains Finance. Do not move journals, ledgers, fiscal periods or generic Accounting types. |
| `accounting/numou-accounting-application/.../close/SyirkahCloseOperations` | Port for calculate, allocate, approve distribution and post distribution | Replace with Syirkah-owned application port/contract; Finance exposes journal/payment operations separately. |
| `accounting/numou-accounting-application/.../close/SyirkahCloseOrchestrator` | Coordinates Syirkah stages in a generic close cycle | Split generic period orchestration (Business Closing/Finance) from Syirkah-specific calculation/distribution use cases. |
| `accounting/numou-accounting-application/.../close/FinancialCloseService` | Generic close service; currently stores cycles in `ConcurrentHashMap` | Do not migrate as a durable close engine. Generic close persistence/orchestration belongs with its approved owner. |
| `accounting/numou-accounting-application/.../islamic/IslamicFinanceService` | In-memory Sukuk registry and Zakat calculation | Keep non-Syirkah Islamic Finance behavior in Finance unless a separate approved capability decision says otherwise. |
| `accounting/numou-accounting-adapter/.../rest/IslamicFinanceResource` | `/api/v1/accounting/islamic` Sukuk and Zakat routes | Not a Syirkah REST API; keep only Finance-owned endpoints. |
| `accounting/numou-accounting-adapter/src/main/resources/db/migration/V10__syirkah_accounting.sql` | Agreement/version/party, business result, calculation snapshot, distribution obligation, idempotency schema | Reconcile against target model; migrate records with provenance; do not assume an active repository adapter exists. |
| `.../V11__syirkah_workflow_hardening.sql` | Distribution settlement and audit-event tables | Reconcile settlement/audit history with target. |
| `.../V12__syirkah_contract_version_lifecycle.sql` | Version status and activation/supersession metadata | Preserve revision history and status transitions. |
| `.../V13__syirkah_mufawadah_type.sql` | Adds Mufawadah contract type | Preserve as historical contract vocabulary; policy applicability remains configurable/reviewed. |
| `syirkah/numou-syirkah-domain` / `numou-syirkah-domain` | Syirkah aggregate, its own akad/contract model, profit/loss allocator, movements, close snapshots, correction and liquidation | Canonical target domain source, but reconcile its contract/allocation overlap with Islamic Finance before transfer. |
| `syirkah/numou-syirkah-application` / `numou-syirkah-application` | Commands, services, repository/transaction/posting/approval/outbox ports | Target application layer after contracts are normalized. |
| `syirkah/numou-syirkah-adapter` / `numou-syirkah-adapter` | JDBC/in-memory persistence, approval/outbox, lifecycle, bridge and Accounting journal adapter | Target adapters after public Finance contracts and persistence migration plan are defined. |
| `syirkah/numou-syirkah-rest` / `numou-syirkah-rest` | REST resource, DTOs, request context, role checks and OpenAPI | Target API after trusted identity/tenant authorization and contracts are tested. |

## 3. Dependency direction observed

- `numou-accounting-domain` POM depends on Foundation and Accounting Multitenancy; it does not declare Islamic Finance.
- `numou-accounting-islamic` depends on Foundation and Accounting Domain.
- `numou-accounting-application` depends on `numou-accounting-islamic` as well as Accounting Domain and other Accounting capabilities.
- `numou-syirkah-adapter` imports `SyirkahBusinessResult` from Islamic Finance. Its Finance source POM lacked a direct dependency; a direct dependency was added on the Finance working branch as an interim compile correction.
- Final target direction: Syirkah consumes Finance's published Accounting posting/payment contracts. Finance must not depend on Syirkah private domain packages. Put any composition that needs both sides in an adapter/composition boundary that does not create a domain cycle.

## 4. Domain overlap to resolve

### 4.1 Agreement and revision

Islamic Finance has:

- `SyirkahContract` and immutable `SyirkahContractVersion`;
- Party terms and contextual roles;
- currency/scale and effective dates;
- loss allocation mode, policy ID/version and policy approval reference;
- agreement evidence, approver and approval time.

The ledger domain has its own `SyirkahContract` with partners, capital, nisbah, clauses, witnesses, ijab-qabul and lifecycle validation.

**Target:** one authoritative Syirkah agreement/revision model. Keep a frozen historical terms snapshot in the ledger only as evidence/reconstitution data; do not permit two independent agreement authorities.

### 4.2 Calculation and allocation

Islamic Finance has `FinancialResult`, `CapitalPosition`, `LossClassification`, `SyirkahCalculationEngine` and immutable `SyirkahCalculationSnapshot`. The snapshot includes contract version, policy ID/version, loss classification, allocation lines, evidence IDs and content hash.

The ledger has its own `FinancialResult`, `ProfitLossAllocator`, `Apportionment`, close allocation and partner movements.

The current `BusinessResultBridge` maps `SyirkahBusinessResult` into the ledger's FinancialResult and ClosePeriod. It does not pass the Islamic calculation snapshot; it also drops contract version and evidence reference. This permits a second allocation path and loses calculation provenance.

**Target:** Syirkah calculates once under the pinned agreement/policy version. The ledger application applies the approved snapshot to append-only partner movements; it must not silently recalculate using another contract or policy.

### 4.3 Closing and distribution

Generic Accounting close currently has a Syirkah task port/orchestrator, but the close cycle service is in-memory. The inspected source tree did not reveal a concrete `SyirkahCloseOperations` adapter.

The Syirkah ledger already models close snapshots, profit disposition, distribution, liabilities and correction. Finance owns general-ledger posting and payment execution.

**Target:** Business Closing owns generic period orchestration; Syirkah owns calculation and partner entitlement/subledger effects; Finance owns journal posting and payment execution. Keep approval, posting and cash settlement as separate states.

## 5. Persistence source map

### 5.1 Ledger schema: `syirkah_ledger_*`

Migrations in `syirkah/numou-syirkah-adapter/src/main/resources/db/migration` include:

- `V20261023_01__syirkah.sql`: ledger header, contract JSON, append-only movements, close snapshots, journal idempotency, hash-chain triggers and tenant RLS.
- `V20261023_02__syirkah_governance_outbox.sql`: maker-checker approval and transactional outbox.
- `V20261028_01__syirkah_akad_formation.sql`: formation evidence/policy.
- `V20261029_01__syirkah_lifecycle.sql`: immutable lifecycle evidence.
- `V20261030_01__syirkah_staff.sql`: staff-related records.
- `V20261030_02__syirkah_trading.sql`: trading-result source records.

### 5.2 Earlier Accounting schema

Migrations in `accounting/numou-accounting-adapter/src/main/resources/db/migration` include:

- `V10__syirkah_accounting.sql`: `syirkah_contract`, `syirkah_contract_version`, `syirkah_contract_party`, `syirkah_business_result`, `syirkah_calculation_snapshot`, `syirkah_distribution_obligation`, `syirkah_command_idempotency`.
- `V11__syirkah_workflow_hardening.sql`: `syirkah_distribution_settlement`, `syirkah_audit_event`.
- `V12__syirkah_contract_version_lifecycle.sql`: version status/activation/supersession.
- `V13__syirkah_mufawadah_type.sql`: Mufawadah type constraint update.

These schema families have different keys and semantics. Accounting rows use tenant/company string scope and contract IDs; the ledger uses tenant UUID and Syirkah UUID. Do not merge tables by name or drop either schema before a source-to-target mapping exists.

### 5.3 Required migration map

At minimum map:

- tenant and company IDs to canonical target scope;
- contract ID and version to one canonical agreement/revision ID;
- party IDs to stable Identity/Party references;
- business result ID and evidence reference to calculation snapshot/source evidence;
- policy ID/version and approval reference;
- calculation ID/hash and per-party allocation;
- movement sequence/hash and close ID/hash;
- distribution obligation, approval and settlement references;
- journal entry and payment execution references;
- outbox event IDs, idempotency keys, actor and audit lineage.

The deterministic UUID bridge currently derives Syirkah ID from tenant/company/contract and close ID from contract/result. Preserve its mapping or publish a versioned replacement; never silently regenerate IDs during extraction.

## 6. Known evidence gaps

- The Islamic Finance domain module contains Syirkah domain types and tests, but no separate Syirkah application/adapter module of its own was found.
- `IslamicFinanceResource` serves Sukuk and Zakat, not Syirkah.
- `SyirkahCloseOperations` is a port; no concrete implementation was found by the source-tree inventory.
- `FinancialCloseService` stores close cycles in memory.
- V10–V13 SQL migrations exist, but a matching Accounting-side Syirkah repository/DAO adapter was not found by Syirkah-specific source paths. Generic DAO names and runtime wiring still need review.
- The Syirkah ledger has JDBC adapters and PostgreSQL integration-test source, but no fresh build or PostgreSQL test was run in this audit.
- The current Finance source bridge loses calculation version/evidence/policy snapshot linkage.

These are findings from repository-tree/POM/source inspection, not proof that no implementation exists under a generic class name. Confirm generic persistence wiring before decommissioning anything.

## 7. Extraction sequence

1. **Contract freeze:** define the canonical agreement revision and calculation snapshot; map legacy field semantics and policy provenance.
2. **Domain consolidation:** merge only after tests demonstrate parity for existing structures and historic behaviors. Keep unsupported cases fail-closed.
3. **Application contracts:** define commands/ports for agreement, calculation, close application, distribution, correction and liquidation.
4. **Finance integration:** use public Accounting posting and payment execution contracts; no direct ledger-table writes.
5. **Persistence migration:** produce a dry-run reconciliation report; preserve IDs, hashes, revision/evidence lineage and idempotency.
6. **Adapters and API:** migrate JDBC/RLS/outbox/approval behavior, then REST/OpenAPI with verified tenant/actor authorization.
7. **Consumer migration:** migrate close orchestration and all API/event consumers; keep compatibility adapters during rollout.
8. **Acceptance:** clean Maven build, domain/property tests, PostgreSQL integration/RLS/concurrency tests, API/contract tests, data reconciliation, consumer build and rollback rehearsal.
9. **Decommission:** remove Finance source modules and old schema only after explicit acceptance and retention/rollback approval.

## 8. Non-goals

- No new general-ledger implementation.
- No new payment processor, wallet or cash-transfer implementation.
- No duplicate identity or generic partnership registry.
- No universal Sharia ruling engine or unreviewed hard-coded madhhab assumptions.
- No deletion or destructive data migration as part of the documentation bootstrap.
- No claim that repository existence or a green domain-only test equals production readiness.

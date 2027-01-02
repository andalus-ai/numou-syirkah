# Numou Syirkah Contributor and Agent Guidelines

These rules complement the [Numou Core contributor guidelines](https://github.com/andalus-ai/numu/blob/main/AGENTS.md).

## Required reading

Before changing code or contracts, consult:

1. [Numou Capability Catalog](https://github.com/andalus-ai/numu/blob/main/docs/catalog/README.md) and the [Domain Capability Matrix](https://github.com/andalus-ai/numu/blob/main/docs/architecture/DOMAIN-CAPABILITY-MATRIX.md).
2. [Syirkah Capability Architecture](docs/architecture/SYIRKAH-CAPABILITY-ARCHITECTURE.md).
3. [Finance Source Migration Inventory](docs/architecture/FINANCE-SOURCE-MIGRATION-INVENTORY.md).
4. The relevant Finance source implementation, tests, migrations and CI before migrating behavior.

Every package/module must be registered in the Numou capability catalog and documented in the module inventory. Do not create a second owner for an existing capability.

## Domain boundaries

- Syirkah owns Sharia-specific agreement/akad lifecycle, policy-bound calculation, partner capital subledger, distribution entitlements, liability decisions, corrections and liquidation.
- Identity owns canonical Party identity. Partnership owns generic participation and collaboration lifecycle.
- Sharia owns reusable policy profiles, applicability and qualified review contracts; Syirkah records the policy/version/evidence used for a specific agreement and calculation.
- Finance owns general-ledger journals, posting, fiscal periods, payment execution, wallet and external settlement rails.
- Business Closing owns generic period orchestration. Syirkah consumes its period/cut-off contracts and contributes Syirkah-specific financial evidence.
- Never create a second general ledger, payment rail, identity registry, generic partnership engine or universal Sharia rulebook here.

## Reliability and policy

- Tenant, company and actor context must come from trusted server-side execution context; identifiers are not authorization.
- Preserve immutable agreement revisions, calculation snapshots, approval evidence and append-only financial movements.
- Distribution recognition must conserve each source profit entitlement: payable recognition plus retained allocation cannot exceed its effective amount. Reversals of source entitlements must not undercut existing payable/retained allocations; reverse dependent allocations first.
- A distribution liability is not a Finance journal posting or cash settlement. Require a transaction-bound current Governance approval gate for new recognition; never accept a client-supplied approval flag or provide a permissive default.
- Side-effecting commands require durable tenant-scoped idempotency and replay-safe semantics.
- Financial amounts use shared Numou Money contracts; record currency, scale, rounding policy and effective date.
- Every automatic allocation pins the agreement version, policy ID/version, calculation version/hash, source evidence and party allocation lines.
- Responsibility allegations, negligence, force majeure and partner recovery require separate evidence and authorized human decisions. A calculation alone does not create a receivable or journal.
- Employment/service arrangements are distinct from partner participation and profit entitlement. Do not encode a universal salary prohibition as a platform invariant.

## Implementation and migration

- Inspect existing Finance source before implementing a behavior.
- Do not copy both Finance Syirkah models unchanged. Reconcile overlapping aggregates and define one canonical target contract first.
- Preserve existing database records, identifiers, hashes and artifact/API compatibility during migration.
- Do not delete Finance source modules until target builds, data reconciliation, consumer migration, rollback and production verification are accepted.
- Keep domain modules framework-neutral; adapters are optional and depend inward on application/domain contracts.
- Run the narrowest tests, architecture checks and the full Maven reactor when available. Report tests not run and environment blockers accurately.

## Pull requests

Explain domain ownership, data/API/event compatibility, tenant/security implications, Sharia policy provenance, migration/rollback, tests run and remaining risks. Do not merge or perform destructive data/source changes without explicit authorization.

# Numou Syirkah

Numou Syirkah is the domain capability for Sharia-specific partnership agreements and their economic lifecycle. It is designed for use by Syirkah Preneur, Syirkah.com / BOSS and other Numou consumers without imposing Syirkah semantics on conventional business capabilities.

**Current state:** initial executable domain/application foundation. The repository now contains a framework-neutral calculation snapshot model, deterministic content hashing, allocation invariants, an approved-snapshot application envelope and an application port. Initial Maven reactor validation and domain/application JUnit tests passed in [CI run 52457268001](https://github.com/andalus-ai/numou-syirkah/actions/runs/52457268001). Durable persistence, adapters, migrations, agreement lifecycle, subledger implementation and production integration remain unimplemented. The Finance source modules remain transitional and must not be removed before compatibility-preserving extraction.

## Current modules

- `numou-syirkah-domain`: immutable calculation artifact and domain-level validation; no framework dependency.
- `numou-syirkah-application`: application command and port for applying approved snapshots; no persistence implementation yet.

CI: [Maven verification workflow](.github/workflows/maven-verify.yml) installs the canonical Numou shared parent from Core and runs the complete current reactor.\n\nThe current Maven version is deliberately `0.2.0-SNAPSHOT` to avoid colliding with the existing `0.1.0-SNAPSHOT` Syirkah artifacts still built from `andalus-ai/numou-finance`. Do not publish or switch consumers until artifact coordinates, source ownership and migration sequencing are agreed.

## Ownership

Syirkah owns:

- versioned Syirkah agreement/akad terms and effective lifecycle;
- agreement-specific participant roles and contribution terms, using canonical Party references;
- profit/loss allocation under the approved agreement and applicable policy version;
- immutable calculation snapshots and evidence provenance;
- partner capital subledger and append-only movements;
- distribution entitlements, liability decisions, corrections and liquidation history;
- coordination of approval and Sharia review evidence.

Syirkah does not own:

- canonical person, organization or Party identity;
- generic partnership/collaboration lifecycle;
- general-ledger accounts, journal posting or accounting periods;
- payment rails, wallet or external cash transfer execution;
- generic business close orchestration;
- universal Sharia policy or scholarly rulings.

## Integration owners

- `numou-identity`: canonical Party references.
- `numou-partnership`: generic multi-party participation and collaboration.
- `numou-sharia`: optional, versioned Sharia policy profiles and qualified review contracts.
- `numou-finance`: general ledger, journal posting, accounting periods, payment execution and settlement rails.
- `numou-business-closing`: generic close-period orchestration.
- `numou-core`: tenancy, shared primitives, trusted execution context and platform contracts.

## Start here

1. Read [AGENTS.md](AGENTS.md) before contributing.
2. Read [Syirkah Capability Architecture](docs/architecture/SYIRKAH-CAPABILITY-ARCHITECTURE.md).
3. Read [Canonical Calculation Application Contract](docs/architecture/CALCULATION-APPLICATION-CONTRACT.md).
4. Read [Finance Source Migration Inventory](docs/architecture/FINANCE-SOURCE-MIGRATION-INVENTORY.md).
5. Do not copy the two Finance source implementations unchanged or delete their source modules before migration acceptance.

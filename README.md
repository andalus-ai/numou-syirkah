# Numou Syirkah

Numou Syirkah is the domain capability for Sharia-specific partnership agreements and their economic lifecycle. It is designed for use by Syirkah Preneur, Syirkah.com / BOSS and other Numou consumers without imposing Syirkah semantics on conventional business capabilities.

**Current state:** architecture bootstrap only. Source implementations remain in `andalus-ai/numou-finance` pending a verified, compatibility-preserving extraction. This repository does not yet contain executable implementation, Maven modules, migrations or production adapters.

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
3. Read [Finance Source Migration Inventory](docs/architecture/FINANCE-SOURCE-MIGRATION-INVENTORY.md).
4. Do not copy the two Finance source implementations unchanged or delete their source modules before migration acceptance.

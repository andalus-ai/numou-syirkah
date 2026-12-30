# Durable Calculation Snapshot Store

## Ownership

A calculation snapshot is a Syirkah-owned immutable economic artifact. Governance owns the deliberation and decision record; Syirkah resolves the typed calculation subject against this store and derives company, agreement revision, calculation hash and Sharia policy provenance from the stored snapshot.

The JDBC adapter stores the snapshot header, allocation lines and evidence references in normalized tables. It does not reconstruct or recalculate an allocation. The existing CalculationSnapshot canonical hash remains the integrity contract.

## Write and replay semantics

- CalculationSnapshotStore.store accepts only snapshots whose canonical SHA-256 hash verifies before persistence.
- Identity is (tenant_id, company_id, calculation_id).
- The first insert writes header, all allocation lines and ordered evidence references in one database transaction.
- A replay of the same identity and hash returns ALREADY_STORED.
- Reusing the same identity with different content fails with SnapshotIdentityConflictException.
- A transaction-scoped advisory lock serializes competing first writes. Database primary keys remain the final concurrency guard.
- Snapshot rows and their allocation/evidence children reject UPDATE and DELETE. Corrections must create a new calculation identity; never mutate a previously approved calculation.

## Read and tenant scope

CalculationSnapshotLookupPort intentionally accepts tenant ID and calculation ID because the Governance decision event is tenant-scoped and does not carry a company ID. The adapter therefore permits tenant-scoped SELECT under RLS, then returns the company ID from the immutable snapshot. Writes remain tenant-and-company scoped. The caller must authorize tenant-level access to the calculation subject before invoking this lookup; this port is not a substitute for end-user company authorization.

## Operational boundary

The store is a persistence adapter and is not yet wired into the calculation-generation orchestration. A deployment must call store after the calculation snapshot is finalized and before publishing a Governance case that references it. Governance decision projection must use this store as its CalculationSnapshotLookupPort implementation. If snapshot persistence fails, do not create or publish an approval request referencing that calculation.

No calculation is recomputed during lookup. A persisted row whose reconstructed content hash fails verification raises SnapshotCorruptionException.

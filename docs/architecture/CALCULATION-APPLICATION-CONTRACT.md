# Canonical Calculation Application Contract

**Status:** Proposed contract baseline; requires implementation and consumer review.  
**Owner:** `andalus-ai/numou-syirkah`  
**Source evidence:** Finance source inspected on `fix/syirkah-islamic-adapter-dependency`.  
**Scope:** Applying an already calculated and approved Syirkah result to the Syirkah partner subledger and requesting downstream Finance posting.

## 1. Decision

The canonical application input is an immutable, policy-bound `SyirkahCalculationSnapshot` carried inside a tenant/company-scoped application envelope. A raw business-period result is not sufficient to create partner allocations or movements.

The current Finance `BusinessResultBridge` accepts `SyirkahBusinessResult`, converts its revenue/cost fields into the ledger's `FinancialResult`, and creates a `ClosePeriod` command. It does not carry the existing `SyirkahCalculationSnapshot`. This is a legacy compatibility path only; it must not be used as the canonical approved-allocation path.

**No ledger-side reallocation:** the Syirkah calculation authority computes once against a pinned agreement revision and policy version. The subledger validates and applies the exact per-party allocation lines. Finance receives separately derived journal instructions through its public posting contract; it does not recalculate Syirkah entitlements.

## 2. Contract envelope

The application contract is versioned independently of the domain snapshot:

```text
ApplyCalculationSnapshot
  contractSchemaVersion
  tenantId
  companyId
  agreementId
  agreementRevision
  sourceClose
    closeCycleId
    periodStart
    periodEnd
    sourceCutoffAt
    sourceResultId
  calculation
    calculationId
    contentHash
    algorithmId
    algorithmVersion
    resultType
    netResult
    currencyCode
    currencyScale
    roundingPolicyId
    roundingPolicyVersion
    agreementRevision
    shariaPolicyId
    shariaPolicyVersion
    lossClassification
    allocations[]
      partyId
      amount
      allocationBasis
      allocationRatio
    evidenceRefs[]
  approval
    state
    approvalId
    approvedBy
    approvedAt
    reviewDecisionRef
  command
    commandId
    idempotencyKey
    requestedAt
    actorRef
    correlationId
    causationId
```

This is a logical schema, not a claim that all fields exist on the current Finance record. The application envelope supplies trusted tenant/company/actor context and workflow references; the calculation authority supplies the calculation artifact and its algorithm/rounding metadata. If a required value cannot be resolved and verified, reject the application rather than synthesize it.

## 3. Field semantics and invariants

### 3.1 Scope and agreement

- `tenantId` and `companyId` are resolved from trusted execution context and the agreement; caller-provided identifiers are assertions to validate, never authorization.
- `agreementId` plus `agreementRevision` identify the immutable terms used for calculation.
- The revision must exist, be valid for the source close period, and match the revision pinned by the calculation.
- Every allocation `partyId` must be a participant in that exact revision. Do not remap a party based on mutable profile data.

### 3.2 Calculation identity and provenance

- `calculationId` is stable and unique within the tenant; `contentHash` is a lowercase SHA-256 digest over a documented canonical serialization.
- Hash input must include all economically material fields: scope, agreement/revision, period/cut-off, algorithm/version, result type, signed net result, currency/scale, rounding policy, Sharia policy/version, loss classification, sorted allocation lines and sorted evidence references.
- Canonical serialization defines UTF-8, normalized identifiers, deterministic field order, decimal representation without exponent notation, and deterministic list ordering. Hash algorithm and canonicalization version are explicit.
- The application layer recomputes the hash over the received canonical payload before accepting it. It must not trust a supplied hash alone.
- A changed input, evidence set, policy, allocation, or algorithm version creates a new calculation identity/hash; never mutate a previously accepted snapshot.

### 3.3 Amounts and allocation

- Amounts are signed decimal strings or exact decimal values at the contract boundary; never binary floating point.
- Currency code and scale are explicit. Do not infer scale from the host JVM default or silently round.
- Rounding policy and version are explicit and immutable for the calculation.
- For `PROFIT`, allocation lines must be non-negative and sum exactly to the positive net result at the declared scale.
- For automatically allocated `LOSS`, allocation lines must sum exactly to the absolute loss and be supported by the permitted loss classification and approved policy.
- For `BREAK_EVEN`, allocation lines are empty and net result is zero.
- `RESPONSIBILITY_REVIEW_REQUIRED` and `POLICY_REVIEW_REQUIRED` are not eligible for automatic partner movement or distribution. They must enter the review workflow with no inferred partner liability.
- Allocation basis/ratio is retained as explanatory provenance; the amount is the authoritative calculated value to apply. The ledger must not recompute the amount from ratios.

### 3.4 Approval

- A calculation snapshot is not automatically approved merely because it is immutable or has a hash.
- Only an explicit `APPROVED` decision with verifiable approval reference, authorized reviewer/approver and policy scope may be applied.
- Review-required, rejected, withdrawn, expired or missing approval states fail closed.
- Approval binds to the exact calculation hash, agreement revision, policy version and evidence set. A change to any of them invalidates that approval.
- Approval and calculation are separate records; preserve both references and their audit trail.

## 4. Application behavior

The application port should express the operation in domain terms, for example:

```java
ApplyCalculationResult apply(ApplyCalculationSnapshot command);
```

The concrete Java API may evolve, but it must provide these semantics:

1. Resolve trusted tenant/company/actor context and authorize access to the agreement and close.
2. Load the immutable agreement revision and verify period applicability.
3. Validate calculation schema version, canonical hash, currency/scale, policy applicability and allocation invariants.
4. Verify all allocation parties belong to the pinned agreement revision.
5. Verify approval binds to the exact snapshot hash and remains valid.
6. Enforce tenant-scoped idempotency using the idempotency key plus canonical request fingerprint.
7. Append one immutable application record and the corresponding partner movements atomically, or use a durable transactional outbox/inbox protocol where storage boundaries differ.
8. Record the source close, calculation, approval, evidence, actor, command, correlation and causation references.
9. Return the canonical prior result for an identical replay. Reject reuse of an idempotency key with a different request fingerprint.
10. Emit a versioned event only after durable commit; consumers deduplicate by event ID and aggregate sequence.

The application operation must not create a journal by writing Finance tables. It requests Finance journal posting through the public Finance application contract and records the returned journal reference/status. Payment execution remains a later, separate operation.

## 5. Idempotency and correction

Use a durable uniqueness boundary at minimum over `(tenantId, idempotencyKey)`. Store the canonical request fingerprint and resulting application ID.

Also enforce uniqueness for the intended application identity, such as `(tenantId, agreementId, calculationId, contentHash)`, subject to explicit domain policy for superseding calculations. An identical replay returns the original application; a conflicting hash or changed payload is a conflict, not a second close.

Corrections never overwrite the applied snapshot or movements. A correction is a new, linked command with reason, actor, approval and source references. It appends reversal/adjustment movements and, where required, requests compensating Finance journals through Finance contracts.

## 6. Legacy bridge compatibility

The current `BusinessResultBridge` is a pre-allocation bridge:

- input: `SyirkahBusinessResult`;
- output: ledger `FinancialResult` and `ClosePeriod`;
- missing from the handoff: calculation ID/hash, contract revision, Sharia policy/version, allocation lines, evidence IDs and approval binding.

Do not silently add snapshot semantics to this bridge while retaining its raw-result recalculation behavior. Introduce a distinct snapshot application port/adapter. Keep the old bridge only for explicitly identified legacy callers during migration, mark it deprecated after consumer inventory, and remove it only after compatibility and data reconciliation gates pass.

The existing `SyirkahCalculationSnapshot` is a useful source artifact, but the inspected record currently does not itself carry tenant/company scope, source close/cut-off, algorithm version, rounding policy, approval state/reference or actor context. These must be supplied and verified by the owning application workflow; they must not be fabricated inside a mapper.

## 7. Contract and test matrix

Required automated tests before production use:

| Scenario | Expected result |
|---|---|
| Valid approved profit snapshot | Exact allocation movements appended once |
| Valid approved ordinary/eligible loss snapshot | Exact loss allocations appended once |
| Break-even snapshot | No allocation movement; close application recorded |
| Responsibility/policy review required | Rejected from automatic application; review workflow required |
| Missing/invalid approval | Fail closed; no movement or journal |
| Agreement revision mismatch | Reject; no side effects |
| Policy version mismatch or out-of-period policy | Reject; no side effects |
| Party absent from pinned revision | Reject; no side effects |
| Hash mismatch or non-canonical decimal | Reject; no side effects |
| Allocation sum mismatch | Reject; no side effects |
| Currency/scale/rounding mismatch | Reject; no silent rounding |
| Identical command replay | Return original application; no duplicate movement/event/journal |
| Same idempotency key, changed payload | Conflict |
| Concurrent duplicate application | Exactly one durable application |
| Outbox publish retry | One logical event; consumer deduplicates |
| Finance posting failure | Snapshot/application retained; posting remains pending/retryable |
| Correction | Append linked reversal/adjustment; original snapshot remains immutable |

Add property tests for allocation sum, canonical serialization/hash stability, deterministic ordering, decimal precision and replay behavior. Add PostgreSQL integration tests for uniqueness, RLS/tenant isolation, transaction/outbox atomicity and concurrent application.

## 8. Migration acceptance

Before switching consumers from the legacy bridge:

- inventory all callers and persisted legacy close records;
- map legacy business result IDs to canonical calculation IDs/hashes where evidence supports it;
- classify records whose policy/version/approval/allocation provenance is missing; do not backfill guessed values;
- preserve deterministic legacy Syirkah/close UUID mappings or publish a versioned mapping table;
- produce a dry-run reconciliation report by tenant/company/agreement/period/party/currency;
- prove old and new consumer behavior for representative profit, loss, break-even, review and correction cases;
- rehearse rollback without deleting source records or migrations.

No destructive migration is included in this contract baseline.


## 9. Executable application service status

The repository now provides a framework-neutral `ApplyCalculationSnapshotService` behind `CalculationApplicationPort`. It:

- compares tenant, company and actor assertions with trusted server-side execution context;
- validates the immutable snapshot hash before entering the transaction;
- checks the idempotency record first inside the transaction, returning the prior application for an identical fingerprint and a conflict for key reuse with a different fingerprint;
- revalidates active agreement revision and policy version, plus authoritative approval state, reviewer authorization, snapshot hash and policy binding inside the transaction;
- appends the exact snapshot allocation lines without recalculation;
- writes the application record and idempotency record and enqueues the application event through the same transaction work contract.

The PostgreSQL JDBC adapter makes all `Work` operations atomic and durable on one connection. It acquires a transaction-scoped advisory lock for the tenant/company/idempotency-key tuple before reading the idempotency record, while the database primary key remains the final uniqueness constraint. It writes the outbox row in the same commit as partner movements and the application record. Agreement and approval readers receive the transaction-bound connection and must use tenant-scoped locking/version checks. The adapter is an initial persistence implementation, not a complete production deployment: canonical evidence-reader composition, least-privilege runtime role configuration and outbox dispatch remain outstanding.

The application unit tests exercise successful application, exact allocation preservation, replay, conflicting key reuse, stale agreement revision, party-membership checks and actor-context mismatch. PostgreSQL Testcontainers integration tests exercise concurrent duplicate requests, same-key conflict, transaction rollback and tenant/company RLS isolation. Outbox dispatch/retry and consumer deduplication remain required production work.

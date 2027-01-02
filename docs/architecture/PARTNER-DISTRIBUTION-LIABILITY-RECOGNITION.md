# Partner distribution liability recognition

## Lifecycle boundary

A PROFIT_ENTITLEMENT is an earned economic allocation, not a payable and not a cash payment. This stage adds an explicit distribution decision and recognizes only the approved portion as DISTRIBUTION_LIABILITY_RECOGNITION. Any portion retained in the business is separately recorded as RETAINED_PROFIT_ALLOCATION.

The sequence remains:

1. calculation approval and profit entitlement materialization;
2. distribution decision approval;
3. atomic liability recognition and retained-profit allocation;
4. Finance journal posting of the recognized payable;
5. payment instruction and settlement through Finance/payment infrastructure.

No step implies the next. This adapter does not post Finance journals or initiate/settle payments.

## Source-entitlement conservation

Every recognition allocation references one immutable PROFIT_ENTITLEMENT movement. Both payable and retained amounts use the exact source reference distribution-entitlement:<movementId>. The domain projection computes the still-available amount as the effective entitlement less effective payable recognition and retention allocations, accounting for explicit reversals.

A source entitlement may be partially recognized across decisions, but total recognized plus retained value cannot exceed its effective entitlement. A reversal of a source entitlement is rejected if it would reduce the entitlement below already recognized or retained amounts. Corrections must reverse the dependent allocation movements first, then reverse the source entitlement.

## Transaction and idempotency

JdbcDistributionLiabilityRecognitionStore serializes on the tenant/company/agreement and idempotency key. It checks the idempotency receipt before revalidating mutable approval state, preserving safe replay of an already committed command. For a new command, it verifies the current ledger sequence, loads the ordered immutable movement stream, checks source ownership/currency/revision and available entitlement, then appends all payable and retained movements through the existing ledger adapter. Movements, sequence, command receipt and outbox event share one PostgreSQL transaction.

The injected DistributionApprovalGate is mandatory. Its implementation must validate the exact current Governance decision on the supplied JDBC connection and must not open a second connection or commit. This keeps approval supersession/revocation and recognition serialized. There is intentionally no permissive default implementation.

## Obligation projection

The append-only partner economic ledger is the write authority for recognition, retention, reversal and later settlement facts. The existing PartnerDistributionObligation domain type is a per-party/per-decision lifecycle projection; it must be reconstructed or updated from these ledger facts by a future application adapter, not independently written as a second financial source of truth. Any future settlement adapter must append the confirmed settlement movement and advance the obligation projection in the same transaction.

## Deliberate non-goals

- No Finance GL account mapping or journal posting.
- No payment instruction, bank execution, or settlement.
- No automatic assumption that all profit entitlements are distributable.
- No deletion or mutation of historical ledger movements.
- No fallback to a client-supplied approval boolean.

The concrete Governance projection for SYIRKAH_DISTRIBUTION decisions and the Finance payable-posting adapter are subsequent integration stages.

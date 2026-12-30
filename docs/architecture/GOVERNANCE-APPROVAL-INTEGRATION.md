# Governance Decision Integration for Syirkah Calculations

## Ownership

- Numou Governance owns deliberation, authority evaluation, immutable decisions and the transactional decision outbox.
- Numou Syirkah owns calculation snapshots, calculation eligibility, approval evidence as applied to its calculation, and all partner-economic materialization.
- Governance carries a typed subject reference and decision facts only. It does not own or copy calculation hashes, agreement revisions, company IDs, currency or Sharia policy facts.
- Syirkah resolves those facts from its authoritative immutable calculation snapshot.

## Accepted event contract

The consumer accepts only:
- event type: `GovernanceDecisionRecorded`;
- schema version: `1`;
- subject type: `SYIRKAH_CALCULATION`;
- decision type: `SYIRKAH_CALCULATION_APPROVAL`.

The decoder is an explicit adapter port. A deployment must implement strict JSON decoding for the Governance v1 envelope and reject unknown/malformed fields or versions. The stable Governance event ID is checked against the decision ID using the same name-based UUID rule as the producer.

The Governance payload fields map as follows:
- `eventId`, `tenantId`, `subjectType`, `subjectValue`, `decisionType`;
- `decisionId`, `nature`, `result`, `outcomeCode`, `rationale`;
- `decidedAt`, `decisionRevision`, `supersedesDecisionId`, `supersessionReason`;
- `recordedBy`, `occurredAt`, `correlationId`.

The event is tenant-scoped, not company-scoped. The consumer obtains company, agreement, agreement revision, calculation hash, Sharia policy ID and policy version from the resolved Syirkah snapshot. It must not invent company identity from Governance metadata.

## Projection and authorization

`GovernanceDecisionProjectionUseCase`:
1. validates the exact subject and decision type;
2. resolves the calculation by tenant and subject value;
3. verifies tenant ownership, calculation identity and the snapshot's content hash;
4. maps APPROVAL/APPROVED to an approved evidence head, REJECTION/REJECTED to a rejected head, and other consistent outcomes to a non-authorizing head;
5. appends immutable decision evidence and advances the current head through the evidence store.

A new decision may replace an existing current head only when it explicitly supersedes that exact decision ID. A first decision cannot name a missing predecessor. Thus a rejection or non-authorizing superseding decision invalidates a prior approval; an unrelated event cannot silently replace it. Duplicate event IDs are accepted only when their canonical event fingerprint matches.

The evidence store is responsible for atomic event deduplication, immutable history insertion and current-head advancement. The PostgreSQL adapter uses a transaction-scoped advisory lock per tenant/company/calculation, tenant/company RLS, and unique event/decision identities.

## Materialization gate

`PersistedCalculationApprovalPolicy` implements the existing Syirkah calculation approval port. Before materialization it verifies:
- the current head is APPROVED;
- the supplied approval ID, actor and timestamp match the recorded Governance decision;
- calculation hash, agreement ID/revision and Sharia policy ID/version match the authoritative snapshot;
- the materialization request does not predate the decision.

The normal append use case still performs independent trusted actor, tenant/company and agreement authorization. The consumer never appends partner ledger movements itself.

## Delivery and remaining deployment integration

The broker adapter must call `GovernanceDecisionConsumer.onMessage` with the outer event ID and tenant ID as well as event type, schema version and payload. The consumer verifies the transport event ID and tenant against the decoded payload before projection, then the adapter acknowledges only after the projection transaction commits. A deployment supplies the concrete v1 decoder and authoritative `CalculationSnapshotLookupPort` implementation. The current repository does not yet expose a durable calculation-snapshot read adapter or a concrete Governance JSON decoder; these remain explicit integration ports, not guessed persistence contracts.

At-least-once delivery is safe because the evidence store deduplicates the stable event ID atomically with its projection. Governance outbox publication is not proof of Syirkah projection, approval eligibility, ledger materialization, Finance posting or cash settlement.

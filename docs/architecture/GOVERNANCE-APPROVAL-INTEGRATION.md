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

The persistence/infrastructure module provides `JacksonGovernanceDecisionEventDecoder`, a strict decoder for the producer's flattened Governance v1 JSONB payload. It enforces the exact field allow-list, required/null fields, JSON types, UUIDs, timestamps, decision revision, duplicate-key rejection, no trailing JSON values, and payload size limits. The stable Governance event ID is checked against the decision ID using the same name-based UUID rule as the producer.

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

`CalculationSnapshotStore` provides immutable, tenant-scoped PostgreSQL persistence and authoritative lookup for finalized calculation snapshots. Snapshot identity replay is idempotent only when the canonical content hash matches; conflicting content for an existing identity is rejected. Snapshot headers, allocation lines and evidence references are append-only.

A new decision may replace an existing current head only when it explicitly supersedes that exact decision ID. A first decision cannot name a missing predecessor. Thus a rejection or non-authorizing superseding decision invalidates a prior approval; an unrelated event cannot silently replace it. Duplicate event IDs are accepted only when their canonical event fingerprint matches.

The evidence store is responsible for atomic event deduplication, immutable history insertion and current-head advancement. The PostgreSQL adapter uses a transaction-scoped advisory lock per tenant/company/calculation, tenant/company RLS, and unique event/decision identities.

## Materialization gate

`PersistedCalculationApprovalPolicy` implements the existing Syirkah calculation approval port. Before materialization it verifies:
- the current head is APPROVED;
- the supplied approval ID, actor and timestamp match the recorded Governance decision;
- calculation hash, agreement ID/revision and Sharia policy ID/version match the authoritative snapshot;
- the materialization request does not predate the decision.

The normal append use case still performs independent trusted actor, tenant/company and agreement authorization. The consumer never appends partner ledger movements itself.

## Delivery and acknowledgement

`GovernanceDecisionDeliveryAdapter` is a broker-neutral inbound delivery boundary. A transport adapter supplies the event type, schema version, outer event ID, tenant ID, payload and acknowledgement callback. The delivery adapter invokes `GovernanceDecisionConsumer.onMessage`; only after decoding, envelope validation, projection and the evidence-store transaction return successfully does it invoke the broker acknowledgement.

If decoding, validation or persistence fails, the acknowledgement callback is not invoked and the exception propagates so the broker can retry or route the message to its configured failure policy. If the projection commits but broker acknowledgement fails, redelivery is expected and safe: the evidence store deduplicates the stable event ID only when the canonical source fingerprint matches. Payload bytes are defensively copied at the delivery boundary.

This module intentionally does not bind to Kafka, AMQP, cloud queues or a broker-specific acknowledgement API. A concrete transport adapter should be added only with the deployment's selected broker and its delivery/lease semantics.

At-least-once delivery is safe because the evidence store deduplicates the stable event ID atomically with its projection. Governance outbox publication is not proof of Syirkah projection, approval eligibility, ledger materialization, Finance posting or cash settlement.

## JDBC composition

`SyirkahGovernanceJdbcIntegration` is the framework-neutral composition root for the PostgreSQL integration. Given the deployment's configured `DataSource`, it wires:
- `JdbcCalculationSnapshotStore` as both the immutable snapshot writer and authoritative lookup port;
- `JdbcCalculationApprovalEvidenceStore` as the durable decision journal/current-head store;
- `JacksonGovernanceDecisionEventDecoder` and `GovernanceDecisionConsumer`;
- `GovernanceDecisionDeliveryAdapter`;
- `PersistedCalculationApprovalPolicy` for calculation materialization.

Call `storeFinalizedCalculation(snapshot)` before opening a Governance case. The method rejects an invalid snapshot hash and accepts an exact idempotent replay; the underlying store rejects conflicting immutable content. The same snapshot store instance is used by the decision projection, avoiding mismatched write/read repositories. The returned approval policy can be injected into `MaterializeCalculationSnapshotUseCase`.

This composition class does not create Governance cases, select a broker, provide trusted actor context, or configure Finance posting. Those remain explicit application/deployment responsibilities.


## Atomic calculation-to-ledger materialization

`JdbcCalculationMaterializationStore` implements the `CalculationMaterializationStore` port. It is the production boundary for applying a finalized calculation to the partner economic ledger.

Within one PostgreSQL transaction it:
1. sets tenant/company RLS scope;
2. acquires the same calculation-approval advisory lock used by Governance decision projection;
3. checks the ledger idempotency receipt first, so a previously committed command can be replayed even if its approval is later superseded;
4. verifies that the exact immutable snapshot exists in `syirkah_calculation_snapshot` and that its agreement revision, Sharia policy, currency and content hash match;
5. locks and verifies the current Governance decision head and its immutable decision evidence; only the exact current APPROVED decision, actor, timestamp, calculation hash, agreement revision and Sharia policy can authorize this command;
6. calls the deployment-provided `AgreementEligibilityPort` using the same JDBC connection to validate the authoritative agreement revision, period coverage and partner eligibility;
7. delegates the append to `JdbcPartnerEconomicLedgerStore.appendWithinTransaction`, which writes the movements, sequence, idempotency receipt and outbox event before the shared transaction commits.

The agreement eligibility adapter is intentionally injected: the repository does not assume a particular agreement schema or workforce/partner persistence layout. It must not open another connection, commit, or perform eligibility checks outside the supplied transaction. Actor authorization remains a separate trusted application check and does not replace agreement/party eligibility.

The adapter verifies movement count, party, amount, movement type, currency, agreement revision, provenance, deterministic movement identity, request fingerprint and event identity against the immutable calculation. A caller cannot substitute a smaller/larger allocation or reuse a calculation hash with altered movement content.

The approval advisory lock serializes materialization against Governance decision supersession. A rejection that wins the lock first blocks a new append. If materialization commits first, a later rejection does not erase the historical economic movements; a retry returns the prior idempotent receipt. Corrections must use explicit compensating economic movements and the Syirkah correction/reversal workflow, not mutate the original ledger.

A failed eligibility check or outbox insert rolls back the ledger sequence, movements, idempotency record and outbox event together. The PostgreSQL integration tests exercise successful append, rejection/supersession, safe committed replay, eligibility failure rollback, forged allocation rejection, and two concurrent identical materialization requests. The concurrency test holds the first transaction inside the eligibility boundary while the second request contends for the same calculation lock; it verifies one append, one sequence advancement, one outbox event, and the same canonical receipt for both callers.

This stage creates only `PROFIT_ENTITLEMENT` or `LOSS_ALLOCATION` movements. It does not recognize a distribution liability, post a Finance journal, issue a payment instruction, or mark cash as settled.

## Runtime delivery sequence

The runtime composition must:
1. persist the finalized calculation snapshot through `storeFinalizedCalculation` before opening a Governance case;
2. publish the Governance outbox event to the selected broker using the Governance outbox lease/at-least-once contract;
3. deliver the broker envelope through `deliveryAdapter().deliver(...)`;
4. acknowledge the broker message only through the callback supplied to `deliver`, after the projection commits;
5. monitor retries and dead-letter outcomes without converting poison messages into successful acknowledgements.

The adapter's successful return means Governance decision evidence has been projected. It does not mean a calculation has been materialized into the partner ledger, posted to Finance, or paid.

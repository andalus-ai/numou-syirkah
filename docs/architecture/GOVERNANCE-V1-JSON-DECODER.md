# GovernanceDecisionRecorded v1 JSON adapter

## Wire contract

`JacksonGovernanceDecisionEventDecoder` implements the application decoder port for the exact flattened JSON payload written by `numou-governance`'s PostgreSQL transactional outbox. The adapter is infrastructure-only; the application contract remains independent of Jackson and broker technologies.

The accepted v1 object has an exact field allow-list: eventId, tenantId, subjectType, subjectValue, decisionType, decisionId, caseId, frameworkId, mandateId, nature, result, outcomeCode, rationale, decidedAt, decisionRevision, supersedesDecisionId, supersessionReason, recordedBy, occurredAt and correlationId. Governance-owned case/framework/mandate identifiers are validated even though Syirkah does not copy them into its approval projection.

## Strictness and failure behavior

- Reject empty payloads and payloads over 64 KiB.
- Reject non-object JSON, malformed JSON, trailing JSON values and duplicate object keys.
- Reject missing and unknown fields; v1 is not an open-ended schema.
- Enforce exact JSON types, UUID syntax, positive decision revision and ISO-8601 instants.
- Require explicit nulls for absent supersession values because Governance emits both keys in its JSONB payload.
- Delegate decision nature/result consistency and stable event identity validation to the immutable application event constructor.
- Never infer a missing tenant, subject, event ID or decision timestamp.

The transport adapter must separately validate the envelope event type and schema version and compare transport event ID/tenant with the decoded payload via `GovernanceDecisionConsumer`. Acknowledge only after projection persistence returns successfully.

## Compatibility

Any additive or renamed Governance payload field requires a new schema version and decoder. Do not loosen v1 to ignore unknown fields: silent acceptance can hide a contract mismatch between independently deployed services.

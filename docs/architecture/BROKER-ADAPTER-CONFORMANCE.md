# Broker Adapter Conformance

Numou Syirkah defines broker-neutral producer and consumer contracts. Provider adapters must preserve these semantics without leaking vendor types into the application module.

## Required producer behavior

An implementation of `OutboxTransportPublisher.AcknowledgedMessagePublisher` must:

- Complete normally only after the broker confirms publication.
- Propagate an acknowledgement failure or timeout; never treat local buffering as broker acceptance.
- Preserve the durable outbox event ID as the message key on every retry.
- Preserve event type, schema version, content type and encoded bytes.
- Treat an ambiguous timeout as at-least-once delivery: the broker may have accepted the first attempt, so the same message key may be published again.

## Required consumer behavior

An implementation of `ConsumerEventSource` must:

- Preserve event ID, tenant/company scope, aggregate metadata, event type, schema version, occurrence time, content type and body.
- Map tenant/company scope from authenticated transport context. Do not trust caller-controlled message headers as authorization.
- Acknowledge only after the application processor confirms the inbox and business effects committed.
- Retry without changing durable event identity or schema metadata.
- Persist quarantine durably before reporting the quarantine operation as complete.
- Keep quarantined events off the normal delivery path unless an explicit replay operation is invoked.

## Reusable conformance suites

The `numou-syirkah-messaging-testkit` Maven module publishes a `tests` classifier containing abstract JUnit 5 suites:

- `AbstractAcknowledgedMessagePublisherContractTest`
- `AbstractConsumerEventSourceContractTest`

Provider modules extend these classes and implement fixture interfaces with real provider clients and disposable broker instances. A mock-only fixture is not sufficient evidence of provider conformance.

The consumer suite checks metadata/identity preservation, durable acknowledgement across consumer restart, retry identity, and durable quarantine across restart. The producer suite checks acknowledgement-before-success, acknowledgement failure propagation, and stable message keys across ambiguous retry.

## Deliberate scope

The testkit has no broker vendor dependency. Provider-specific TLS/authentication, permissions, cluster topology, retention, dead-letter configuration, metrics and operational recovery remain the provider adapter's responsibility and require provider-owned integration tests.

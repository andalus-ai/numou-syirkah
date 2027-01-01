# Distribution Obligation Lifecycle

## Purpose

A partner's profit entitlement is an economic result of an approved Syirkah calculation. It is not automatically a payable and is not evidence that cash has been transferred.

This lifecycle introduces a separate, durable obligation only after an authorized distribution decision. It keeps four facts distinct:

1. **Economic entitlement** — the partner's result from an approved closing calculation, recorded in the Syirkah economic subledger.
2. **Distribution decision** — an authorized decision to distribute a defined amount for a defined period, after applying the agreement's reserve, retained-profit and distributable-profit rules.
3. **Distribution obligation** — the recognized amount payable to a named partner, with calculation and decision provenance.
4. **Settlement** — an externally confirmed payment/transfer fact, reconciled against the obligation.

Recognition must never infer that the company has sufficient cash, that a payment has been initiated, or that payment has completed.

## Domain boundary

`PartnerDistributionObligation` is a Syirkah domain aggregate. It records tenant, company, agreement revision, partner, source calculation ID/hash, distribution decision ID, period, amount, currency, recognition time and optional due time.

Its immutable lifecycle is:

- `OPEN`: recognized, with no confirmed settlement.
- `PARTIALLY_SETTLED`: one or more confirmed settlements exist and an outstanding amount remains.
- `SETTLED`: confirmed settlements equal the recognized amount.
- `CANCELLED`: withdrawn before any settlement has been confirmed.

A settlement carries an external settlement reference and a stable settlement ID. Replaying the same settlement ID and content is idempotent; reusing the ID with different content is rejected. Cumulative settlements cannot exceed the obligation. Amounts must respect the obligation currency scale and settlements cannot predate recognition.

Cancellation is permitted only before any settlement. A partially settled obligation must not be erased or silently cancelled; any correction requires an explicit compensating business process and audit evidence.

## Accounting and payment boundary

Syirkah owns the contractual distribution decision and obligation provenance. It does not own general-ledger journal posting, bank/payment execution, payment rails, or bank reconciliation.

- `numou-syirkah` publishes versioned obligation-recognized, obligation-cancelled and settlement-confirmed facts.
- `numou-finance` owns accounting recognition/posting according to the configured accounting policy and owns payment execution when that capability is selected.
- Finance references the Syirkah obligation ID as its source identity; it must not create a second competing obligation record in Syirkah.
- A settlement confirmation is accepted only from a trusted Finance/payment/reconciliation adapter and is idempotent by external settlement identity.

## Sharia and agreement policy

The distribution decision must be checked against the applicable agreement revision and its approved policy before obligations are recognized. The calculation result alone is insufficient.

The policy must define distributable profit, retained profit, reserves, partner allocation, distribution timing, and any required governance/Sharia approval. Loss allocation remains governed by the agreement and applicable Sharia policy; it must not be transformed into a profit distribution payable.

Partner/management roles do not imply employee wages. Compensation for an `ajir` is a separate workforce/employment obligation and must not be modeled as a partner distribution entitlement.

## Persistence requirements for the next stage

The JDBC adapter must persist the obligation, settlement facts, idempotency keys and outbox events atomically. Required constraints include tenant-scoped obligation identity, unique settlement identity, immutable source provenance, non-negative outstanding balance, and a database-enforced ceiling that prevents settlement totals exceeding recognition under concurrent writes.

The aggregate in this stage establishes domain invariants. It does not yet claim durable persistence, transactional outbox delivery, Finance integration, or payment execution.

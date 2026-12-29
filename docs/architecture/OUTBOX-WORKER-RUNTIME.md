# Outbox Worker Runtime and Operations

## Ownership and composition

The application module provides a small JDK-only polling lifecycle around
`OutboxDispatcher`. It does not select a broker, dependency-injection
container, scheduler framework, metrics SDK or tracing SDK.

The deployment/composition layer constructs:
- a tenant/company-scoped `OutboxWorkerConfig`;
- an `OutboxDispatchPort` implementation (PostgreSQL in this repository);
- an `EventPublisher` that returns only after broker acknowledgement;
- an `OutboxWorkerObserver` bridge to the host's metrics, tracing and health
  facilities.

One worker instance handles one tenant/company scope. Deploy multiple workers
for independent scopes or additional concurrency. Database claims, leases and
fencing tokens coordinate multiple processes; an in-memory scheduler is not
a distributed lock.

## Lifecycle

`OutboxWorker.start()` is one-shot and creates a single-thread scheduled
executor using fixed-delay polling. A cycle never overlaps another cycle in
the same worker. A transient runtime failure is reported and does not cancel
future polls. `close()` cancels future polling, waits for the active cycle
up to the configured shutdown timeout, then interrupts as a last resort.

`runOnce()` is also available for externally managed schedulers and
deterministic operations. Concurrent invocations are skipped, not queued.

The worker exposes a read-only health snapshot with lifecycle state, cycle
timestamps, last successful cycle, last failure and last dispatch result.
Health is process-local; production readiness/liveness policy belongs to the
hosting service.

## Configuration

- Keep the batch size bounded (1..500); begin conservatively and tune using
  observed publish latency and backlog.
- Lease duration must exceed the publisher's configured request timeout plus
  normal scheduling/acknowledgement overhead. If a publish can exceed its
  lease, another worker may reclaim and republish the same event.
- Poll interval controls empty-queue query frequency and delivery latency.
- Graceful shutdown timeout should cover normal in-flight publish completion.
- Use stable, unique worker IDs for diagnostics; never use event IDs as metric
  labels.

The JDBC lease fencing protects database state from stale acknowledgements.
It cannot retract a message already accepted by a broker. Delivery therefore
remains at-least-once and downstream consumers must deduplicate by event ID.

## Observability contract

`OutboxWorkerObserver` is a dependency-free bridge. A host can implement it
using Micrometer, OpenTelemetry or its existing telemetry stack.

Recommended low-cardinality metrics:
- worker cycles started/completed/failed/skipped;
- claimed, published, retry-scheduled, dead-lettered and lease-lost totals;
- cycle duration histogram;
- current worker state and time since last successful cycle;
- outbox pending/in-flight/dead counts and oldest pending-event age, obtained
  from a separately tenant-authorized operational query.

Use bounded labels such as service, environment, worker pool and outcome.
Do not label metrics with tenant IDs, company IDs, aggregate IDs, event IDs,
payload values or partner/person identifiers. Put high-cardinality correlation
data in access-controlled structured logs or traces instead.

Alert on sustained cycle failures, oldest pending age, growing dead-letter
count, repeated lease loss and workers that stop completing cycles. Dead-letter
inspection/replay must be an authorized operator workflow with recorded actor
and reason; use the existing audited replay operation.

## Delivery semantics

The worker does not claim exactly-once delivery. A broker can acknowledge a
publish and the process can fail before the database records `PUBLISHED`.
The same stable event ID may then be published again. Consumers must use the
transactional inbox contract and perform their durable effects on the supplied
connection.

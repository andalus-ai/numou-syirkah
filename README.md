# Numou Syirkah

Reusable Sharia partnership capabilities, calculation snapshots, partner economic ledger and integration contracts.

## Kafka production runtime

The optional `numou-syirkah-messaging-runtime` module composes the Kafka provider
with PostgreSQL outbox and transactional inbox adapters. It owns producer and
consumer lifecycle, per-tenant/company worker configuration, shutdown ordering
and health snapshots. See [Kafka Production Runtime Composition](docs/architecture/KAFKA-PRODUCTION-RUNTIME.md)
and the [runtime module README](numou-syirkah-messaging-runtime/README.md).

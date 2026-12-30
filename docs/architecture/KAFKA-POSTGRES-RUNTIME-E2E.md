# Kafka + PostgreSQL Runtime End-to-End Verification

The runtime module contains a real-broker integration test that starts Apache
Kafka and PostgreSQL 16 through Testcontainers and exercises the composed
`KafkaSyirkahRuntime`.

## Verified flow

1. Seed a durable outbox event in PostgreSQL.
2. Start the composed runtime with a non-superuser PostgreSQL role.
3. Claim the event through the real JDBC outbox adapter and publish it to a
   real Kafka topic using the acknowledged producer.
4. Consume it through the Kafka manual-ack source and the broker-neutral
   consumer runtime.
5. Validate the registered event schema.
6. Insert the consumer inbox identity and business projection using the same
   JDBC transaction.
7. Commit the Kafka source offset only after the database processor returns.
8. Inject a one-time PostgreSQL failure when the outbox worker attempts to
   mark the already-published event as delivered. The failed database
   acknowledgement leaves the event retryable, so the worker republishes the
   same durable event ID to Kafka.
9. Verify the second broker record is acknowledged by the consumer while the
   committed inbox deduplicates it without repeating the business effect.
10. Verify that a second tenant's pending outbox event is not claimed and that
    the handler cannot read another tenant's business projection under forced
    PostgreSQL row-level security.

The test uses a fixed trusted tenant/company resolver because it runs inside an
isolated test deployment. Production deployments must supply an authenticated
or trusted-routing resolver; the test does not establish that Kafka headers
are trustworthy.

## Delivery semantics

The test verifies the actual PostgreSQL -> Kafka -> PostgreSQL path and injects
the critical ambiguous-publication window: Kafka acknowledges the first publish,
but PostgreSQL fails the outbox acknowledgement. The retry republishes the same
event identity, and the inbox suppresses the duplicate business effect. It does not claim a
distributed transaction between Kafka and PostgreSQL. A crash after the
consumer database commit but before offset commit is handled by redelivery
and the transactional inbox. A crash after Kafka producer acknowledgement
but before the outbox row is marked published can cause duplicate publication.

## Run

From the repository root:

```bash
mvn -B -ntp -pl numou-syirkah-messaging-runtime -am verify
```

Docker must be available for the Testcontainers integration test. On CI runners
without Docker, the class is configured to be disabled rather than silently
substituting mocks.

# Numou Syirkah Messaging Adapter Testkit

This module packages reusable JUnit 5 broker-adapter contract suites as the Maven test-jar classifier.

Provider adapters should extend:

- `AbstractAcknowledgedMessagePublisherContractTest` for producer acknowledgement semantics.
- `AbstractConsumerEventSourceContractTest` for consumer identity, durable acknowledgement, retry and quarantine semantics.

Each provider test must supply a disposable broker fixture that exercises the real provider adapter. The fixtures are intentionally provider-owned: the testkit does not embed Testcontainers for a particular broker or add Kafka, RabbitMQ, NATS, or vendor SDK dependencies.

The suites verify transport boundary behavior, not broker configuration, security policy or provider availability. Provider projects must add their own integration dependencies and ensure the test broker is isolated.

## Maven dependency

After publishing/installing the reactor artifact, add this test-scoped dependency to a provider adapter module:

```xml
<dependency>
    <groupId>tech.kayys.numou</groupId>
    <artifactId>numou-syirkah-messaging-testkit</artifactId>
    <version>${numou.version}</version>
    <classifier>tests</classifier>
    <type>test-jar</type>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>tech.kayys.numou</groupId>
    <artifactId>numou-syirkah-application</artifactId>
    <version>${numou.version}</version>
    <scope>test</scope>
</dependency>
<dependency>
    <groupId>org.junit.jupiter</groupId>
    <artifactId>junit-jupiter</artifactId>
    <scope>test</scope>
</dependency>
```

Subclass the abstract suites in the provider module's `src/test/java`. Implement each fixture using the real adapter and a broker instance dedicated to that test run. Do not replace the adapter with a mock: the point is to verify actual provider acknowledgement, retry, quarantine and identity behavior.

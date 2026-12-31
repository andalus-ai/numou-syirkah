package tech.kayys.numou.syirkah.messaging.runtime;

import java.time.Clock;
import java.util.Objects;

import javax.sql.DataSource;

import tech.kayys.numou.syirkah.application.outbox.OutboxDispatcher;
import tech.kayys.numou.syirkah.application.outbox.OutboxWorker;
import tech.kayys.numou.syirkah.application.outbox.OutboxWorkerConfig;
import tech.kayys.numou.syirkah.application.outbox.OutboxWorkerObserver;
import tech.kayys.numou.syirkah.application.outbox.transport.EventCodec;
import tech.kayys.numou.syirkah.application.outbox.transport.EventSchemaRegistry;
import tech.kayys.numou.syirkah.application.outbox.transport.OutboxTransportPublisher;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerFailureClassifier;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerRuntime;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerRuntimeConfig;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerRuntimeObserver;
import tech.kayys.numou.syirkah.messaging.kafka.KafkaAcknowledgedMessagePublisher;
import tech.kayys.numou.syirkah.messaging.kafka.KafkaConsumerEventSource;
import tech.kayys.numou.syirkah.messaging.kafka.TrustedTenantCompanyScopeResolver;
import tech.kayys.numou.syirkah.persistence.jdbc.JdbcConsumerEventProcessor;
import tech.kayys.numou.syirkah.persistence.jdbc.JdbcInboxPort;
import tech.kayys.numou.syirkah.persistence.jdbc.JdbcOutboxDispatchPort;

/**
 * Owns the production lifecycle joining PostgreSQL outbox/inbox adapters to Kafka.
 *
 * The runtime is deliberately scoped to one tenant/company pair. Construct one
 * instance per authorized scope. The supplied event handler must perform every
 * durable business write on the JDBC connection passed by JdbcConsumerEventProcessor.
 */
public final class KafkaSyirkahRuntime implements AutoCloseable {
    private final KafkaAcknowledgedMessagePublisher publisher;
    private final KafkaConsumerEventSource source;
    private final OutboxWorker outboxWorker;
    private final ConsumerRuntime consumerRuntime;
    private boolean started;
    private boolean closed;

    private KafkaSyirkahRuntime(KafkaAcknowledgedMessagePublisher publisher,
                                KafkaConsumerEventSource source,
                                OutboxWorker outboxWorker,
                                ConsumerRuntime consumerRuntime) {
        this.publisher = publisher;
        this.source = source;
        this.outboxWorker = outboxWorker;
        this.consumerRuntime = consumerRuntime;
    }

    public static KafkaSyirkahRuntime create(
            KafkaSyirkahRuntimeConfig config,
            DataSource dataSource,
            EventCodec codec,
            EventSchemaRegistry schemas,
            JdbcConsumerEventProcessor.JdbcConsumerEventHandler eventHandler,
            TrustedTenantCompanyScopeResolver scopeResolver,
            Clock clock,
            OutboxWorkerObserver outboxObserver,
            ConsumerRuntimeObserver consumerObserver) {

        Objects.requireNonNull(config, "config");
        Objects.requireNonNull(dataSource, "dataSource");
        Objects.requireNonNull(codec, "codec");
        Objects.requireNonNull(schemas, "schemas");
        Objects.requireNonNull(eventHandler, "eventHandler");
        Objects.requireNonNull(scopeResolver, "scopeResolver");
        Objects.requireNonNull(clock, "clock");

        KafkaAcknowledgedMessagePublisher publisher = null;
        KafkaConsumerEventSource source = null;
        try {
            publisher = KafkaAcknowledgedMessagePublisher.create(
                    config.producerProperties(), config.topic(), config.acknowledgementTimeout());
            source = KafkaConsumerEventSource.create(
                    config.consumerProperties(), config.quarantineProducerProperties(),
                    config.topic(), config.quarantineTopic(), config.acknowledgementTimeout(), scopeResolver);

            var transportPublisher = new OutboxTransportPublisher(codec, publisher);
            var dispatcher = new OutboxDispatcher(
                    new JdbcOutboxDispatchPort(dataSource),
                    transportPublisher,
                    clock,
                    new OutboxDispatcher.RetryPolicy(
                            config.outboxRetryInitialDelay(), config.outboxRetryMaximumDelay()),
                    config.maxOutboxAttempts());
            var outboxWorker = new OutboxWorker(
                    dispatcher,
                    new OutboxWorkerConfig(
                            config.tenantId(), config.companyId(), config.workerId(),
                            config.outboxBatchSize(), config.leaseDuration(),
                            config.outboxInitialDelay(), config.outboxPollInterval(), config.shutdownTimeout()),
                    outboxObserver == null ? OutboxWorkerObserver.noop() : outboxObserver,
                    clock);

            var inboxProcessor = new JdbcConsumerEventProcessor(
                    new JdbcInboxPort(dataSource), config.consumerName(), eventHandler);
            var consumerRuntime = new ConsumerRuntime(
                    source,
                    schemas,
                    inboxProcessor,
                    ConsumerFailureClassifier.conservativeDefault(),
                    new ConsumerRuntimeConfig(
                            config.consumerId(), config.consumerBatchSize(),
                            config.consumerPollTimeout(), config.consumerPollInterval(),
                            config.consumerRetryDelay(), config.shutdownTimeout()),
                    consumerObserver == null ? ConsumerRuntimeObserver.noop() : consumerObserver,
                    clock);
            return new KafkaSyirkahRuntime(publisher, source, outboxWorker, consumerRuntime);
        } catch (RuntimeException failure) {
            closeQuietly(source);
            closeQuietly(publisher);
            throw failure;
        }
    }

    /** Starts the consumer before the producer worker so this process can receive immediately. */
    public synchronized void start() {
        if (closed) throw new IllegalStateException("runtime is closed");
        if (started) throw new IllegalStateException("runtime has already been started");
        consumerRuntime.start();
        try {
            outboxWorker.start();
            started = true;
        } catch (RuntimeException failure) {
            consumerRuntime.close();
            throw failure;
        }
    }

    public OutboxWorker.HealthSnapshot outboxHealth() { return outboxWorker.health(); }
    public ConsumerRuntime.HealthSnapshot consumerHealth() { return consumerRuntime.health(); }

    @Override
    public synchronized void close() {
        if (closed) return;
        closed = true;
        RuntimeException failure = null;
        try {
            consumerRuntime.close();
        } catch (RuntimeException closeFailure) {
            failure = closeFailure;
        }
        try {
            outboxWorker.close();
        } catch (RuntimeException closeFailure) {
            if (failure == null) failure = closeFailure;
            else failure.addSuppressed(closeFailure);
        }
        closeQuietly(source);
        closeQuietly(publisher);
        if (failure != null) throw failure;
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) return;
        try {
            closeable.close();
        } catch (Exception ignored) {
            // Preserve the primary construction/shutdown failure.
        }
    }
}

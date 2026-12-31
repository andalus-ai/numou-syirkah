package tech.kayys.numou.syirkah.messaging.kafka;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;

import tech.kayys.numou.syirkah.application.outbox.transport.ReceivedEvent;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerEventSource;

/**
 * Pull-based Kafka consumer with explicit acknowledgement, retry and DLQ routing.
 * One outstanding delivery per instance preserves sequential offset commits.
 */
public final class KafkaConsumerEventSource implements ConsumerEventSource, AutoCloseable {
    private final Consumer<String, byte[]> consumer;
    private final Producer<String, byte[]> quarantineProducer;
    private final String topic;
    private final String quarantineTopic;
    private final Duration acknowledgementTimeout;
    private final TrustedTenantCompanyScopeResolver scopeResolver;
    private final boolean closeClients;
    private final Map<TopicPartition, RetryPosition> delayedRetries = new java.util.HashMap<>();
    private EventDeliveryImpl outstanding;
    private Thread ownerThread;

    public KafkaConsumerEventSource(Consumer<String, byte[]> consumer,
                                    Producer<String, byte[]> quarantineProducer,
                                    String topic, String quarantineTopic,
                                    Duration acknowledgementTimeout,
                                    TrustedTenantCompanyScopeResolver scopeResolver) {
        this(consumer, quarantineProducer, topic, quarantineTopic, acknowledgementTimeout, scopeResolver, false);
    }

    private KafkaConsumerEventSource(Consumer<String, byte[]> consumer,
                                     Producer<String, byte[]> quarantineProducer,
                                     String topic, String quarantineTopic,
                                     Duration acknowledgementTimeout,
                                     TrustedTenantCompanyScopeResolver scopeResolver,
                                     boolean closeClients) {
        this.consumer = Objects.requireNonNull(consumer, "consumer");
        this.quarantineProducer = Objects.requireNonNull(quarantineProducer, "quarantineProducer");
        this.topic = required(topic, "topic");
        this.quarantineTopic = required(quarantineTopic, "quarantineTopic");
        this.acknowledgementTimeout = positive(acknowledgementTimeout, "acknowledgementTimeout");
        this.scopeResolver = Objects.requireNonNull(scopeResolver, "scopeResolver");
        this.closeClients = closeClients;
        this.consumer.subscribe(Set.of(topic));
    }

    public static KafkaConsumerEventSource create(Properties consumerProperties,
                                                   Properties quarantineProducerProperties,
                                                   String topic, String quarantineTopic,
                                                   Duration acknowledgementTimeout,
                                                   TrustedTenantCompanyScopeResolver scopeResolver) {
        Properties cp = new Properties();
        cp.putAll(Objects.requireNonNull(consumerProperties, "consumerProperties"));
        cp.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        cp.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        cp.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false");
        cp.put(ConsumerConfig.ENABLE_AUTO_OFFSET_STORE_CONFIG, "false");
        cp.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, "1");
        cp.put(ConsumerConfig.ISOLATION_LEVEL_CONFIG, "read_committed");

        Properties pp = new Properties();
        pp.putAll(Objects.requireNonNull(quarantineProducerProperties, "quarantineProducerProperties"));
        pp.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        pp.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        pp.put(ProducerConfig.ACKS_CONFIG, "all");
        pp.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");

        return new KafkaConsumerEventSource(new KafkaConsumer<>(cp), new KafkaProducer<>(pp),
                topic, quarantineTopic, acknowledgementTimeout, scopeResolver, true);
    }

    @Override
    public synchronized EventDelivery receive(Duration timeout) throws Exception {
        assertOwnerThread();
        if (outstanding != null) throw new IllegalStateException("resolve the outstanding Kafka delivery before receiving another");
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) throw new IllegalArgumentException("timeout must not be negative");
        long deadline = System.nanoTime() + timeout.toNanos();

        while (true) {
            resumeDueRetries();
            long remaining = deadline - System.nanoTime();
            if (remaining < 0) return null;
            Duration pollDuration = Duration.ofNanos(Math.max(0, remaining));
            if (!delayedRetries.isEmpty()) {
                long nextResume = delayedRetries.values().stream().mapToLong(r -> r.resumeAtNanos).min().orElse(deadline);
                pollDuration = Duration.ofNanos(Math.max(0, Math.min(remaining, nextResume - System.nanoTime())));
            }
            ConsumerRecords<String, byte[]> records = consumer.poll(pollDuration);
            if (!records.isEmpty()) {
                for (ConsumerRecord<String, byte[]> record : records) {
                    TopicPartition partition = new TopicPartition(record.topic(), record.partition());
                    if (delayedRetries.containsKey(partition)) continue;
                    try {
                        TrustedTenantCompanyScope scope = scopeResolver.resolve(record);
                        ReceivedEvent event = KafkaEventHeaders.toEvent(record, scope);
                        outstanding = new EventDeliveryImpl(record, event);
                        return outstanding;
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw interrupted;
                    } catch (Exception invalidEnvelope) {
                        quarantineMalformedRecord(record, invalidEnvelope);
                    }
                }
            }
            if (System.nanoTime() >= deadline) return null;
        }
    }

    private void resumeDueRetries() {
        long now = System.nanoTime();
        var iterator = delayedRetries.entrySet().iterator();
        Set<TopicPartition> assignment = consumer.assignment();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (!assignment.contains(entry.getKey())) {
                // A rebalance revoked this partition. Its uncommitted offset will
                // be redelivered on reassignment; the local delay cannot survive it.
                iterator.remove();
            } else if (now >= entry.getValue().resumeAtNanos) {
                consumer.seek(entry.getKey(), entry.getValue().offset);
                consumer.resume(Set.of(entry.getKey()));
                iterator.remove();
            }
        }
    }

    /** Poison records without usable metadata are durably copied to the system DLQ. */
    private void quarantineMalformedRecord(ConsumerRecord<String, byte[]> record, Exception failure)
            throws Exception {
        RecordHeaders headers = new RecordHeaders(record.headers());
        KafkaEventHeaders.add(headers, KafkaEventHeaders.QUARANTINE_REASON, "invalid event envelope");
        KafkaEventHeaders.add(headers, KafkaEventHeaders.QUARANTINE_FAILURE, failure.getClass().getName());
        KafkaEventHeaders.add(headers, KafkaEventHeaders.ORIGINAL_TOPIC, record.topic());
        KafkaEventHeaders.add(headers, KafkaEventHeaders.ORIGINAL_PARTITION, Integer.toString(record.partition()));
        KafkaEventHeaders.add(headers, KafkaEventHeaders.ORIGINAL_OFFSET, Long.toString(record.offset()));
        ProducerRecord<String, byte[]> deadLetter = new ProducerRecord<>(quarantineTopic, null,
                record.key(), record.value(), headers);
        try {
            quarantineProducer.send(deadLetter).get(acknowledgementTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (Exception publishFailure) {
            throw new IllegalStateException("malformed Kafka event could not be durably quarantined", publishFailure);
        }
        consumer.commitSync(Map.of(new TopicPartition(record.topic(), record.partition()),
                new OffsetAndMetadata(record.offset() + 1)), acknowledgementTimeout);
    }

    private void assertOwnerThread() {
        if (ownerThread == null) ownerThread = Thread.currentThread();
        if (ownerThread != Thread.currentThread()) {
            throw new IllegalStateException("KafkaConsumerEventSource must be used by one owning thread");
        }
    }

    private final class EventDeliveryImpl implements EventDelivery {
        private final ConsumerRecord<String, byte[]> record;
        private final ReceivedEvent event;
        private boolean resolved;

        private EventDeliveryImpl(ConsumerRecord<String, byte[]> record, ReceivedEvent event) {
            this.record = record;
            this.event = event;
        }

        @Override public ReceivedEvent event() { return event; }

        @Override
        public void acknowledge() {
            synchronized (KafkaConsumerEventSource.this) {
                ensureCurrent();
                consumer.commitSync(Map.of(partition(), new OffsetAndMetadata(record.offset() + 1)),
                        acknowledgementTimeout);
                resolve();
            }
        }

        @Override
        public void retry(Duration delay, String reason) {
            synchronized (KafkaConsumerEventSource.this) {
                ensureCurrent();
                Objects.requireNonNull(delay, "delay");
                if (delay.isNegative()) throw new IllegalArgumentException("retry delay must not be negative");
                TopicPartition partition = partition();
                if (delay.isZero()) {
                    consumer.seek(partition, record.offset());
                } else {
                    consumer.pause(Set.of(partition));
                    delayedRetries.put(partition, new RetryPosition(record.offset(),
                            System.nanoTime() + delay.toNanos()));
                }
                resolve();
            }
        }

        @Override
        public void quarantine(String reason, Throwable failure) throws Exception {
            synchronized (KafkaConsumerEventSource.this) {
                ensureCurrent();
                Objects.requireNonNull(reason, "reason");
                RecordHeaders headers = new RecordHeaders(record.headers());
                KafkaEventHeaders.add(headers, KafkaEventHeaders.QUARANTINE_REASON, reason);
                KafkaEventHeaders.add(headers, KafkaEventHeaders.QUARANTINE_FAILURE,
                        failure == null ? "unknown" : failure.getClass().getName());
                KafkaEventHeaders.add(headers, KafkaEventHeaders.ORIGINAL_TOPIC, record.topic());
                KafkaEventHeaders.add(headers, KafkaEventHeaders.ORIGINAL_PARTITION, Integer.toString(record.partition()));
                KafkaEventHeaders.add(headers, KafkaEventHeaders.ORIGINAL_OFFSET, Long.toString(record.offset()));
                ProducerRecord<String, byte[]> deadLetter = new ProducerRecord<>(quarantineTopic, null,
                        record.key(), record.value(), headers);
                try {
                    quarantineProducer.send(deadLetter).get(acknowledgementTimeout.toMillis(), TimeUnit.MILLISECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw interrupted;
                } catch (Exception failureToQuarantine) {
                    throw new IllegalStateException("Kafka quarantine publication was not acknowledged", failureToQuarantine);
                }
                consumer.commitSync(Map.of(partition(), new OffsetAndMetadata(record.offset() + 1)),
                        acknowledgementTimeout);
                resolve();
            }
        }

        private TopicPartition partition() { return new TopicPartition(record.topic(), record.partition()); }

        private void ensureCurrent() {
            assertOwnerThread();
            if (resolved || outstanding != this) throw new IllegalStateException("Kafka delivery is no longer active");
        }

        private void resolve() {
            resolved = true;
            outstanding = null;
        }
    }

    @Override
    public synchronized void close() {
        if (closeClients) {
            consumer.close(acknowledgementTimeout);
            quarantineProducer.close(acknowledgementTimeout);
        }
    }

    private record RetryPosition(long offset, long resumeAtNanos) { }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }

    private static Duration positive(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isZero() || value.isNegative()) throw new IllegalArgumentException(name + " must be positive");
        return value;
    }
}

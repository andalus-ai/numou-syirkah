package tech.kayys.numou.syirkah.messaging.kafka;

import java.time.Duration;
import java.util.Objects;
import java.util.Properties;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;

import tech.kayys.numou.syirkah.application.outbox.transport.EncodedEventMessage;
import tech.kayys.numou.syirkah.application.outbox.transport.OutboxTransportPublisher.AcknowledgedMessagePublisher;

/** Kafka producer adapter that returns only after broker acknowledgement. */
public final class KafkaAcknowledgedMessagePublisher implements AcknowledgedMessagePublisher, AutoCloseable {
    private final Producer<String, byte[]> producer;
    private final String topic;
    private final Duration acknowledgementTimeout;
    private final boolean closeProducer;

    public KafkaAcknowledgedMessagePublisher(Producer<String, byte[]> producer, String topic,
                                             Duration acknowledgementTimeout) {
        this(producer, topic, acknowledgementTimeout, false);
    }

    private KafkaAcknowledgedMessagePublisher(Producer<String, byte[]> producer, String topic,
                                              Duration acknowledgementTimeout, boolean closeProducer) {
        this.producer = Objects.requireNonNull(producer, "producer");
        this.topic = required(topic, "topic");
        this.acknowledgementTimeout = positive(acknowledgementTimeout, "acknowledgementTimeout");
        this.closeProducer = closeProducer;
    }

    public static KafkaAcknowledgedMessagePublisher create(Properties properties, String topic,
                                                             Duration acknowledgementTimeout) {
        Properties configured = new Properties();
        configured.putAll(Objects.requireNonNull(properties, "properties"));
        configured.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        configured.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        configured.put(ProducerConfig.ACKS_CONFIG, "all");
        configured.put(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG, "true");
        return new KafkaAcknowledgedMessagePublisher(new KafkaProducer<>(configured), topic,
                acknowledgementTimeout, true);
    }

    @Override
    public void publishAndAwaitAcknowledgement(EncodedEventMessage message) throws Exception {
        Objects.requireNonNull(message, "message");
        ProducerRecord<String, byte[]> record = new ProducerRecord<>(topic, null,
                message.messageKey(), message.body(), KafkaEventHeaders.from(message));
        try {
            producer.send(record).get(acknowledgementTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw interrupted;
        } catch (ExecutionException | TimeoutException failure) {
            throw new KafkaPublishException("Kafka did not acknowledge event " + message.messageKey(), failure);
        }
    }

    @Override public void close() {
        if (closeProducer) producer.close(acknowledgementTimeout);
    }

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

    public static final class KafkaPublishException extends Exception {
        public KafkaPublishException(String message, Throwable cause) { super(message, cause); }
    }
}

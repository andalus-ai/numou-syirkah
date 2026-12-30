package tech.kayys.numou.syirkah.messaging.kafka;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import tech.kayys.numou.syirkah.application.outbox.transport.EncodedEventMessage;
import tech.kayys.numou.syirkah.application.outbox.transport.EventEnvelope;
import tech.kayys.numou.syirkah.application.outbox.transport.OutboxTransportPublisher.AcknowledgedMessagePublisher;
import tech.kayys.numou.syirkah.testkit.messaging.AbstractAcknowledgedMessagePublisherContractTest;

@Testcontainers(disabledWithoutDocker = true)
class KafkaMessagingAdapterIntegrationTest extends AbstractAcknowledgedMessagePublisherContractTest {
    @Container
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0"));

    @Override
    protected PublisherFixture createFixture() throws Exception {
        String topic = "numou-producer-contract-" + UUID.randomUUID();
        try (AdminClient admin = AdminClient.create(Map.of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1))).all().get(15, TimeUnit.SECONDS);
        }
        return new KafkaPublisherFixture(KafkaAcknowledgedMessagePublisher.create(
                producerProperties(), topic, Duration.ofSeconds(10)));
    }

    @Test
    void encodedMessageCarriesDurableOutboxMetadataWithoutChangingPayload() throws Exception {
        String topic = "numou-envelope-metadata-" + UUID.randomUUID();
        try (AdminClient admin = AdminClient.create(Map.of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1))).all().get(15, TimeUnit.SECONDS);
        }
        var adapter = KafkaAcknowledgedMessagePublisher.create(producerProperties(), topic, Duration.ofSeconds(10));
        byte[] body = "{\"opaque\":true}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        EventEnvelope envelope = new EventEnvelope("evt-1", "tenant-1", "company-1",
                "TestAggregate", "aggregate-1", 1, "TestEvent", 1,
                Instant.parse("2026-12-30T00:00:00Z"), 1, new String(body, java.nio.charset.StandardCharsets.UTF_8));
        EncodedEventMessage message = new EncodedEventMessage("evt-1", "application/json", "TestEvent", 1, body)
                .withEnvelope(envelope);
        adapter.publishAndAwaitAcknowledgement(message);
        adapter.close();

        Properties consumerProperties = new Properties();
        consumerProperties.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        consumerProperties.put(ConsumerConfig.GROUP_ID_CONFIG, "metadata-reader-" + UUID.randomUUID());
        consumerProperties.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        consumerProperties.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
        consumerProperties.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
        try (KafkaConsumer<String, byte[]> consumer = new KafkaConsumer<>(consumerProperties)) {
            consumer.subscribe(List.of(topic));
            var records = consumer.poll(Duration.ofSeconds(10));
            var record = records.iterator().next();
            assertEquals("evt-1", record.key());
            assertArrayEquals(body, record.value());
            assertEquals("tenant-1", KafkaEventHeaders.required(record, KafkaEventHeaders.TENANT_ID));
            assertEquals("company-1", KafkaEventHeaders.required(record, KafkaEventHeaders.COMPANY_ID));
            assertEquals("TestAggregate", KafkaEventHeaders.required(record, KafkaEventHeaders.AGGREGATE_TYPE));
            assertEquals("aggregate-1", KafkaEventHeaders.required(record, KafkaEventHeaders.AGGREGATE_ID));
            assertEquals("1", KafkaEventHeaders.required(record, KafkaEventHeaders.AGGREGATE_SEQUENCE));
        }
    }

    @Test
    void brokerRejectionIsPropagatedAsPublishFailure() throws Exception {
        var adapter = KafkaAcknowledgedMessagePublisher.create(
                producerProperties(), "invalid topic name", Duration.ofSeconds(10));
        try {
            EncodedEventMessage message = new EncodedEventMessage("evt-invalid", "tenant-1", "company-1",
                    "TestAggregate", "aggregate-1", 1, Instant.parse("2026-12-30T00:00:00Z"),
                    "application/json", "TestEvent", 1, new byte[]{1});
            assertThrows(Exception.class, () -> adapter.publishAndAwaitAcknowledgement(message));
        } finally {
            adapter.close();
        }
    }

    private static Properties producerProperties() {
        Properties properties = new Properties();
        properties.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        properties.put(ProducerConfig.CLIENT_ID_CONFIG, "numou-syirkah-kafka-test");
        properties.put(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG, "10000");
        properties.put(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG, "15000");
        return properties;
    }

    private static final class KafkaPublisherFixture implements PublisherFixture {
        private final KafkaAcknowledgedMessagePublisher adapter;
        private final List<String> acceptedKeys = new ArrayList<>();
        private boolean failNext;

        private KafkaPublisherFixture(KafkaAcknowledgedMessagePublisher adapter) { this.adapter = adapter; }

        @Override
        public AcknowledgedMessagePublisher publisher() {
            return message -> {
                adapter.publishAndAwaitAcknowledgement(message);
                acceptedKeys.add(message.messageKey());
                if (failNext) {
                    failNext = false;
                    throw new IOException("simulated lost acknowledgement after broker acceptance");
                }
            };
        }

        @Override public void failNextAcknowledgement() { failNext = true; }
        @Override public boolean isAcknowledged(String key) { return acceptedKeys.contains(key); }
        @Override public List<String> acceptedMessageKeys() { return List.copyOf(acceptedKeys); }
        @Override public void close() { adapter.close(); }
    }
}

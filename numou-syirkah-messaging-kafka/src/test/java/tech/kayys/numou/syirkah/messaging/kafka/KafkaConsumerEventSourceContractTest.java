package tech.kayys.numou.syirkah.messaging.kafka;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Duration;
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
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.header.internals.RecordHeaders;
import org.apache.kafka.common.serialization.ByteArrayDeserializer;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import tech.kayys.numou.syirkah.application.outbox.transport.ReceivedEvent;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerEventSource;
import tech.kayys.numou.syirkah.testkit.messaging.AbstractConsumerEventSourceContractTest;

@Testcontainers(disabledWithoutDocker = true)
class KafkaConsumerEventSourceContractTest extends AbstractConsumerEventSourceContractTest {
    @Container
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0"));

    @Override
    protected BrokerFixture createFixture() throws Exception {
        String topic = "numou-consumer-contract-" + UUID.randomUUID();
        String dlq = topic + "-dlq";
        String group = "numou-consumer-group-" + UUID.randomUUID();
        try (AdminClient admin = AdminClient.create(Map.of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(topic, 1, (short) 1),
                    new NewTopic(dlq, 1, (short) 1))).all().get(15, TimeUnit.SECONDS);
        }
        return new KafkaBrokerFixture(topic, dlq, group);
    }

    @Test
    void malformedEnvelopeIsQuarantinedInsteadOfPoisoningThePartition() throws Exception {
        try (BrokerFixture fixture = createFixture()) {
            KafkaBrokerFixture kafkaFixture = (KafkaBrokerFixture) fixture;
            kafkaFixture.enqueueMalformed("malformed-event");
            assertNull(fixture.source().receive(Duration.ofSeconds(5)));
            assertTrue(fixture.isQuarantined("malformed-event"));
        }
    }

    private static Properties producerProperties() {
        Properties p = new Properties();
        p.put(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        p.put(ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class.getName());
        p.put(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class.getName());
        p.put(ProducerConfig.ACKS_CONFIG, "all");
        return p;
    }

    private static final class KafkaBrokerFixture implements BrokerFixture {
        private final String topic;
        private final String dlq;
        private final String group;
        private final KafkaProducer<String, byte[]> producer = new KafkaProducer<>(producerProperties());
        private final Map<String, Long> recordOffsets = new java.util.concurrent.ConcurrentHashMap<>();
        private KafkaConsumerEventSource source;

        private KafkaBrokerFixture(String topic, String dlq, String group) {
            this.topic = topic;
            this.dlq = dlq;
            this.group = group;
            restartConsumer();
        }

        @Override
        public void enqueue(ReceivedEvent event) throws Exception {
            RecordHeaders headers = new RecordHeaders();
            KafkaEventHeaders.add(headers, KafkaEventHeaders.CONTENT_TYPE, event.contentType());
            KafkaEventHeaders.add(headers, KafkaEventHeaders.EVENT_TYPE, event.eventType());
            KafkaEventHeaders.add(headers, KafkaEventHeaders.SCHEMA_VERSION, Integer.toString(event.schemaVersion()));
            KafkaEventHeaders.add(headers, KafkaEventHeaders.TENANT_ID, event.tenantId());
            KafkaEventHeaders.add(headers, KafkaEventHeaders.COMPANY_ID, event.companyId());
            KafkaEventHeaders.add(headers, KafkaEventHeaders.AGGREGATE_TYPE, event.aggregateType());
            KafkaEventHeaders.add(headers, KafkaEventHeaders.AGGREGATE_ID, event.aggregateId());
            KafkaEventHeaders.add(headers, KafkaEventHeaders.AGGREGATE_SEQUENCE, Long.toString(event.aggregateSequence()));
            KafkaEventHeaders.add(headers, KafkaEventHeaders.OCCURRED_AT, event.occurredAt().toString());
            var metadata = producer.send(new ProducerRecord<>(topic, null, event.eventId(), event.body(), headers))
                    .get(10, TimeUnit.SECONDS);
            recordOffsets.put(event.eventId(), metadata.offset());
        }

        void enqueueMalformed(String eventId) throws Exception {
            producer.send(new ProducerRecord<>(topic, eventId, new byte[]{1, 2, 3}))
                    .get(10, TimeUnit.SECONDS);
        }

        @Override public ConsumerEventSource source() { return source; }

        @Override
        public void restartConsumer() {
            if (source != null) source.close();
            Properties cp = new Properties();
            cp.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
            cp.put(ConsumerConfig.GROUP_ID_CONFIG, group);
            cp.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            source = KafkaConsumerEventSource.create(cp, producerProperties(), topic, dlq,
                    Duration.ofSeconds(10), record -> new TrustedTenantCompanyScope(
                            KafkaEventHeaders.required(record, KafkaEventHeaders.TENANT_ID),
                            KafkaEventHeaders.required(record, KafkaEventHeaders.COMPANY_ID)));
        }

        @Override
        public boolean isAcknowledged(String eventId) throws Exception {
            Long recordOffset = recordOffsets.get(eventId);
            if (recordOffset == null) return false;
            try (AdminClient admin = AdminClient.create(Map.of(
                    AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
                var committed = admin.listConsumerGroupOffsets(group).partitionsToOffsetAndMetadata()
                        .get(10, TimeUnit.SECONDS).get(new org.apache.kafka.common.TopicPartition(topic, 0));
                return committed != null && committed.offset() > recordOffset;
            }
        }

        @Override
        public boolean isQuarantined(String eventId) {
            Properties cp = new Properties();
            cp.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
            cp.put(ConsumerConfig.GROUP_ID_CONFIG, "numou-dlq-inspector-" + UUID.randomUUID());
            cp.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
            cp.put(ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class.getName());
            cp.put(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ByteArrayDeserializer.class.getName());
            try (KafkaConsumer<String, byte[]> inspector = new KafkaConsumer<>(cp)) {
                inspector.subscribe(List.of(dlq));
                long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
                while (System.nanoTime() < deadline) {
                    for (var record : inspector.poll(Duration.ofMillis(250))) {
                        if (eventId.equals(record.key())) return true;
                    }
                }
                return false;
            }
        }

        @Override public void close() {
            if (source != null) source.close();
            producer.close();
        }
    }
}

package tech.kayys.numou.syirkah.messaging.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;
import java.util.Properties;

import org.junit.jupiter.api.Test;

class KafkaSyirkahRuntimeConfigTest {

    @Test
    void copiesKafkaPropertiesAtConstructionAndOnAccess() {
        Properties producer = new Properties();
        producer.put("bootstrap.servers", "broker:9092");
        KafkaSyirkahRuntimeConfig config = config(producer);

        producer.put("bootstrap.servers", "mutated:9092");
        assertEquals("broker:9092", config.producerProperties().getProperty("bootstrap.servers"));

        Properties returned = config.producerProperties();
        returned.put("bootstrap.servers", "also-mutated:9092");
        assertEquals("broker:9092", config.producerProperties().getProperty("bootstrap.servers"));
    }

    @Test
    void rejectsLeaseThatCannotOutliveBrokerAcknowledgementTimeout() {
        assertThrows(IllegalArgumentException.class, () -> new KafkaSyirkahRuntimeConfig(
                "tenant-a", "company-a", "outbox-a", "consumer-a", "consumer-name",
                "events", "events-dlq", 10, 10, 5,
                Duration.ofSeconds(10), Duration.ofSeconds(10),
                Duration.ZERO, Duration.ofSeconds(1),
                Duration.ofMillis(100), Duration.ofMillis(100),
                Duration.ofSeconds(1), Duration.ofSeconds(30),
                Duration.ofSeconds(1), Duration.ofSeconds(5),
                new Properties(), new Properties(), new Properties()));
    }

    @Test
    void rejectsUsingTheSameTopicForEventsAndQuarantine() {
        assertThrows(IllegalArgumentException.class, () -> new KafkaSyirkahRuntimeConfig(
                "tenant-a", "company-a", "outbox-a", "consumer-a", "consumer-name",
                "events", "events", 10, 10, 5,
                Duration.ofSeconds(2), Duration.ofSeconds(10),
                Duration.ZERO, Duration.ofSeconds(1),
                Duration.ofMillis(100), Duration.ofMillis(100),
                Duration.ofSeconds(1), Duration.ofSeconds(30),
                Duration.ofSeconds(1), Duration.ofSeconds(5),
                new Properties(), new Properties(), new Properties()));
    }

    private static KafkaSyirkahRuntimeConfig config(Properties producer) {
        return new KafkaSyirkahRuntimeConfig(
                "tenant-a", "company-a", "outbox-a", "consumer-a", "consumer-name",
                "events", "events-dlq", 10, 10, 5,
                Duration.ofSeconds(2), Duration.ofSeconds(15),
                Duration.ZERO, Duration.ofSeconds(1),
                Duration.ofMillis(100), Duration.ofMillis(100),
                Duration.ofSeconds(1), Duration.ofSeconds(30),
                Duration.ofSeconds(1), Duration.ofSeconds(5),
                producer, new Properties(), new Properties());
    }
}

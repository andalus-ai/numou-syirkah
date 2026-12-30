package tech.kayys.numou.syirkah.messaging.runtime;

import java.time.Duration;
import java.util.Objects;
import java.util.Properties;

/**
 * Immutable deployment configuration for one tenant/company messaging runtime.
 * Supply Kafka bootstrap, TLS/SASL and credential properties from the deployment
 * secret/configuration provider; never store credentials in source control.
 */
public record KafkaSyirkahRuntimeConfig(
        String tenantId,
        String companyId,
        String workerId,
        String consumerId,
        String consumerName,
        String topic,
        String quarantineTopic,
        int outboxBatchSize,
        int consumerBatchSize,
        int maxOutboxAttempts,
        Duration acknowledgementTimeout,
        Duration leaseDuration,
        Duration outboxInitialDelay,
        Duration outboxPollInterval,
        Duration consumerPollTimeout,
        Duration consumerPollInterval,
        Duration outboxRetryInitialDelay,
        Duration outboxRetryMaximumDelay,
        Duration consumerRetryDelay,
        Duration shutdownTimeout,
        Properties producerProperties,
        Properties consumerProperties,
        Properties quarantineProducerProperties) {

    public KafkaSyirkahRuntimeConfig {
        tenantId = required(tenantId, "tenantId");
        companyId = required(companyId, "companyId");
        workerId = required(workerId, "workerId");
        consumerId = required(consumerId, "consumerId");
        consumerName = required(consumerName, "consumerName");
        topic = required(topic, "topic");
        quarantineTopic = required(quarantineTopic, "quarantineTopic");
        if (topic.equals(quarantineTopic)) {
            throw new IllegalArgumentException("topic and quarantineTopic must differ");
        }
        if (outboxBatchSize < 1 || outboxBatchSize > 500) {
            throw new IllegalArgumentException("outboxBatchSize must be 1..500");
        }
        if (consumerBatchSize < 1 || consumerBatchSize > 500) {
            throw new IllegalArgumentException("consumerBatchSize must be 1..500");
        }
        if (maxOutboxAttempts < 1) {
            throw new IllegalArgumentException("maxOutboxAttempts must be positive");
        }
        acknowledgementTimeout = positive(acknowledgementTimeout, "acknowledgementTimeout");
        leaseDuration = positive(leaseDuration, "leaseDuration");
        if (leaseDuration.compareTo(acknowledgementTimeout) <= 0) {
            throw new IllegalArgumentException(
                    "leaseDuration must exceed acknowledgementTimeout; include codec and network overhead");
        }
        outboxInitialDelay = nonNegative(outboxInitialDelay, "outboxInitialDelay");
        outboxPollInterval = positive(outboxPollInterval, "outboxPollInterval");
        consumerPollTimeout = positive(consumerPollTimeout, "consumerPollTimeout");
        consumerPollInterval = positive(consumerPollInterval, "consumerPollInterval");
        outboxRetryInitialDelay = positive(outboxRetryInitialDelay, "outboxRetryInitialDelay");
        outboxRetryMaximumDelay = positive(outboxRetryMaximumDelay, "outboxRetryMaximumDelay");
        if (outboxRetryMaximumDelay.compareTo(outboxRetryInitialDelay) < 0) {
            throw new IllegalArgumentException("outboxRetryMaximumDelay must be >= initial delay");
        }
        consumerRetryDelay = positive(consumerRetryDelay, "consumerRetryDelay");
        shutdownTimeout = positive(shutdownTimeout, "shutdownTimeout");
        producerProperties = copy(producerProperties, "producerProperties");
        consumerProperties = copy(consumerProperties, "consumerProperties");
        quarantineProducerProperties = copy(quarantineProducerProperties, "quarantineProducerProperties");
    }

    @Override public Properties producerProperties() { return copy(producerProperties, "producerProperties"); }
    @Override public Properties consumerProperties() { return copy(consumerProperties, "consumerProperties"); }
    @Override public Properties quarantineProducerProperties() {
        return copy(quarantineProducerProperties, "quarantineProducerProperties");
    }

    private static Properties copy(Properties value, String name) {
        Objects.requireNonNull(value, name);
        Properties result = new Properties();
        result.putAll(value);
        return result;
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }

    private static Duration positive(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isZero() || value.isNegative() || value.toMillis() < 1) {
            throw new IllegalArgumentException(name + " must be at least one millisecond");
        }
        return value;
    }

    private static Duration nonNegative(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isNegative() || (!value.isZero() && value.toMillis() < 1)) {
            throw new IllegalArgumentException(name + " must be zero or at least one millisecond");
        }
        return value;
    }
}

package tech.kayys.numou.syirkah.application.outbox.transport.consumer;

import java.time.Duration;
import java.util.Objects;

public record ConsumerRuntimeConfig(
        String consumerId,
        int batchSize,
        Duration pollTimeout,
        Duration pollInterval,
        Duration retryDelay,
        Duration shutdownTimeout) {
    public ConsumerRuntimeConfig {
        consumerId = required(consumerId, "consumerId");
        if (batchSize < 1 || batchSize > 500) throw new IllegalArgumentException("batchSize must be 1..500");
        positive(pollTimeout, "pollTimeout");
        positive(pollInterval, "pollInterval");
        positive(retryDelay, "retryDelay");
        positive(shutdownTimeout, "shutdownTimeout");
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }

    private static void positive(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isZero() || value.isNegative()) throw new IllegalArgumentException(name + " must be positive");
    }
}

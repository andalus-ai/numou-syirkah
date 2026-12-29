package tech.kayys.numou.syirkah.application.outbox;

import java.time.Duration;
import java.util.Objects;

/** Immutable execution settings for one tenant/company-scoped outbox worker. */
public record OutboxWorkerConfig(
        String tenantId,
        String companyId,
        String workerId,
        int batchSize,
        Duration leaseDuration,
        Duration initialDelay,
        Duration pollInterval,
        Duration shutdownTimeout) {

    public OutboxWorkerConfig {
        tenantId = required(tenantId, "tenantId");
        companyId = required(companyId, "companyId");
        workerId = required(workerId, "workerId");
        if (batchSize < 1 || batchSize > 500)
            throw new IllegalArgumentException("batchSize must be 1..500");
        positiveMillis(leaseDuration, "leaseDuration");
        nonNegativeMillis(initialDelay, "initialDelay");
        positiveMillis(pollInterval, "pollInterval");
        positiveMillis(shutdownTimeout, "shutdownTimeout");
    }

    OutboxDispatchPort.ClaimRequest claimRequest() {
        return new OutboxDispatchPort.ClaimRequest(tenantId, companyId, workerId, batchSize, leaseDuration);
    }

    private static void positiveMillis(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isZero() || value.isNegative() || value.toMillis() < 1)
            throw new IllegalArgumentException(name + " must be at least one millisecond");
    }

    private static void nonNegativeMillis(Duration value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isNegative() || (!value.isZero() && value.toMillis() < 1))
            throw new IllegalArgumentException(name + " must be zero or at least one millisecond");
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}

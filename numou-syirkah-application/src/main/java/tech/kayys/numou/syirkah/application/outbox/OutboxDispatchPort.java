package tech.kayys.numou.syirkah.application.outbox;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Persistence boundary for at-least-once transactional outbox delivery. */
public interface OutboxDispatchPort {
    List<ClaimedEvent> claim(ClaimRequest request);
    boolean markPublished(String tenantId, String companyId, String eventId, String leaseToken, Instant publishedAt);
    FailureDisposition markFailed(String tenantId, String companyId, String eventId, String leaseToken,
                                  String error, Instant retryAt, int maxAttempts);
    boolean replayDeadLetter(String tenantId, String companyId, String eventId,
                             String actorRef, String reason, Instant requestedAt);

    record ClaimRequest(String tenantId, String companyId, String workerId, int batchSize,
                        Duration leaseDuration) {
        public ClaimRequest {
            tenantId = required(tenantId, "tenantId");
            companyId = required(companyId, "companyId");
            workerId = required(workerId, "workerId");
            if (batchSize < 1 || batchSize > 500) throw new IllegalArgumentException("batchSize must be 1..500");
            Objects.requireNonNull(leaseDuration, "leaseDuration");
            if (leaseDuration.isZero() || leaseDuration.isNegative() || leaseDuration.toMillis() < 1) throw new IllegalArgumentException("leaseDuration must be at least one millisecond");
        }
    }

    record ClaimedEvent(String eventId, String tenantId, String companyId, String aggregateType,
                        String aggregateId, long aggregateSequence, String eventType, int schemaVersion,
                        String payload, Instant occurredAt, int attempt, String leaseToken) {
        public ClaimedEvent {
            eventId = required(eventId, "eventId");
            tenantId = required(tenantId, "tenantId");
            companyId = required(companyId, "companyId");
            aggregateType = required(aggregateType, "aggregateType");
            aggregateId = required(aggregateId, "aggregateId");
            eventType = required(eventType, "eventType");
            payload = Objects.requireNonNull(payload, "payload");
            Objects.requireNonNull(occurredAt, "occurredAt");
            leaseToken = required(leaseToken, "leaseToken");
            if (aggregateSequence < 1 || schemaVersion < 1 || attempt < 1) throw new IllegalArgumentException("sequence, schema version and attempt must be positive");
        }
    }

    enum FailureDisposition { RETRY_SCHEDULED, DEAD_LETTERED, LEASE_LOST }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}

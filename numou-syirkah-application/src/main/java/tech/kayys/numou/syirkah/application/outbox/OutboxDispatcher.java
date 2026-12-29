package tech.kayys.numou.syirkah.application.outbox;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;

/**
 * Broker-neutral at-least-once dispatcher. Publication and database acknowledgement
 * are separate operations; consumers must deduplicate by event ID.
 */
public final class OutboxDispatcher {
    private final OutboxDispatchPort outbox;
    private final EventPublisher publisher;
    private final Clock clock;
    private final RetryPolicy retryPolicy;
    private final int maxAttempts;

    public OutboxDispatcher(OutboxDispatchPort outbox, EventPublisher publisher, Clock clock,
                            RetryPolicy retryPolicy, int maxAttempts) {
        this.outbox = Objects.requireNonNull(outbox, "outbox");
        this.publisher = Objects.requireNonNull(publisher, "publisher");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.retryPolicy = Objects.requireNonNull(retryPolicy, "retryPolicy");
        if (maxAttempts < 1) throw new IllegalArgumentException("maxAttempts must be positive");
        this.maxAttempts = maxAttempts;
    }

    public DispatchResult dispatch(OutboxDispatchPort.ClaimRequest request) {
        var claimed = outbox.claim(request);
        int published = 0;
        int retried = 0;
        int deadLettered = 0;
        int leaseLost = 0;
        for (var event : claimed) {
            try {
                publisher.publish(event);
                if (outbox.markPublished(event.tenantId(), event.companyId(), event.eventId(),
                        event.leaseToken(), clock.instant())) published++;
                else leaseLost++;
            } catch (Exception failure) {
                Instant retryAt = clock.instant().plus(retryPolicy.delayForAttempt(event.attempt()));
                var disposition = outbox.markFailed(event.tenantId(), event.companyId(), event.eventId(),
                        event.leaseToken(), safeMessage(failure), retryAt, maxAttempts);
                switch (disposition) {
                    case RETRY_SCHEDULED -> retried++;
                    case DEAD_LETTERED -> deadLettered++;
                    case LEASE_LOST -> leaseLost++;
                }
            }
        }
        return new DispatchResult(claimed.size(), published, retried, deadLettered, leaseLost);
    }

    private static String safeMessage(Exception failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) message = failure.getClass().getSimpleName();
        return message.length() <= 2000 ? message : message.substring(0, 2000);
    }

    @FunctionalInterface
    public interface EventPublisher {
        /** Return only after the broker has acknowledged publication. */
        void publish(OutboxDispatchPort.ClaimedEvent event) throws Exception;
    }

    public record RetryPolicy(Duration initialDelay, Duration maximumDelay) {
        public RetryPolicy {
            Objects.requireNonNull(initialDelay, "initialDelay");
            Objects.requireNonNull(maximumDelay, "maximumDelay");
            if (initialDelay.isNegative() || initialDelay.isZero()
                    || maximumDelay.compareTo(initialDelay) < 0)
                throw new IllegalArgumentException("retry delays must be positive and maximum >= initial");
        }

        public Duration delayForAttempt(int attempt) {
            if (attempt < 1) throw new IllegalArgumentException("attempt must be positive");
            long multiplier = 1L << Math.min(attempt - 1, 30);
            try {
                Duration delay = initialDelay.multipliedBy(multiplier);
                return delay.compareTo(maximumDelay) > 0 ? maximumDelay : delay;
            } catch (ArithmeticException overflow) {
                return maximumDelay;
            }
        }
    }

    public record DispatchResult(int claimed, int published, int retryScheduled,
                                 int deadLettered, int leaseLost) {}
}

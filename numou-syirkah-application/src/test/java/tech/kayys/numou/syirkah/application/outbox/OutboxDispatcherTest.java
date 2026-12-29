package tech.kayys.numou.syirkah.application.outbox;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class OutboxDispatcherTest {
    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");

    @Test
    void publishesThenAcknowledgesOnlyAfterPublisherReturns() {
        var port = new FakePort(event(1));
        var dispatcher = new OutboxDispatcher(port, ignored -> port.published = true,
                Clock.fixed(NOW, ZoneOffset.UTC),
                new OutboxDispatcher.RetryPolicy(Duration.ofSeconds(2), Duration.ofSeconds(30)), 5);

        var result = dispatcher.dispatch(request());

        assertEquals(new OutboxDispatcher.DispatchResult(1, 1, 0, 0, 0), result);
        assertTrue(port.published);
        assertEquals(NOW, port.publishedAt.get());
    }

    @Test
    void publisherFailureSchedulesCappedExponentialRetry() {
        var port = new FakePort(event(3));
        var dispatcher = new OutboxDispatcher(port, ignored -> { throw new IllegalStateException("broker unavailable"); },
                Clock.fixed(NOW, ZoneOffset.UTC),
                new OutboxDispatcher.RetryPolicy(Duration.ofSeconds(2), Duration.ofSeconds(10)), 5);

        var result = dispatcher.dispatch(request());

        assertEquals(new OutboxDispatcher.DispatchResult(1, 0, 1, 0, 0), result);
        assertEquals(NOW.plusSeconds(8), port.retryAt.get());
        assertEquals("broker unavailable", port.error.get());
    }

    @Test
    void rejectsSubMillisecondLeaseAndInvalidRetryPolicy() {
        assertThrows(IllegalArgumentException.class, () ->
                new OutboxDispatchPort.ClaimRequest("t", "c", "worker", 1, Duration.ofNanos(1)));
        assertThrows(IllegalArgumentException.class, () ->
                new OutboxDispatcher.RetryPolicy(Duration.ofSeconds(2), Duration.ofSeconds(1)));
    }

    private static OutboxDispatchPort.ClaimRequest request() {
        return new OutboxDispatchPort.ClaimRequest("tenant", "company", "worker", 10, Duration.ofSeconds(30));
    }

    private static OutboxDispatchPort.ClaimedEvent event(int attempt) {
        return new OutboxDispatchPort.ClaimedEvent("event-1", "tenant", "company", "AGGREGATE",
                "aggregate-1", 1, "ExampleEvent", 1, "{}", NOW, attempt, "00000000-0000-0000-0000-000000000001");
    }

    private static final class FakePort implements OutboxDispatchPort {
        private final List<ClaimedEvent> events;
        private boolean published;
        private final AtomicReference<Instant> publishedAt = new AtomicReference<>();
        private final AtomicReference<Instant> retryAt = new AtomicReference<>();
        private final AtomicReference<String> error = new AtomicReference<>();

        private FakePort(ClaimedEvent event) { this.events = List.of(event); }
        @Override public List<ClaimedEvent> claim(ClaimRequest request) { return events; }
        @Override public boolean markPublished(String tenantId, String companyId, String eventId,
                                               String leaseToken, Instant at) {
            publishedAt.set(at);
            return published;
        }
        @Override public FailureDisposition markFailed(String tenantId, String companyId, String eventId,
                                                       String leaseToken, String message, Instant at, int maxAttempts) {
            error.set(message);
            retryAt.set(at);
            return FailureDisposition.RETRY_SCHEDULED;
        }
        @Override public boolean replayDeadLetter(String tenantId, String companyId, String eventId,
                                                  String actorRef, String reason, Instant at) { return false; }
    }
}

package tech.kayys.numou.syirkah.application.outbox;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class OutboxWorkerTest {
    private static final Instant NOW = Instant.parse("2026-12-29T00:00:00Z");

    @Test
    void manualCycleUpdatesHealthAndObserverWithoutFrameworkDependencies() {
        var port = new FakePort();
        var observations = new AtomicInteger();
        var observer = new OutboxWorkerObserver() {
            @Override public void onCycleCompleted(String workerId, OutboxDispatcher.DispatchResult result, long duration) {
                observations.incrementAndGet();
            }
        };
        var worker = new OutboxWorker(dispatcher(port), config(Duration.ZERO, Duration.ofSeconds(1)),
                observer, Clock.fixed(NOW, ZoneOffset.UTC));

        var result = worker.runOnce();

        assertEquals(1, result.claimed());
        assertEquals(1, result.published());
        assertEquals(1, observations.get());
        assertEquals(NOW, worker.health().lastSuccessfulAt());
        assertNull(worker.health().lastFailure());
        assertEquals(OutboxWorker.State.NEW, worker.health().state());
        worker.close();
        assertEquals(OutboxWorker.State.STOPPED, worker.health().state());
    }

    @Test
    void concurrentManualCyclesAreSkippedRatherThanOverlapped() throws Exception {
        var port = new BlockingPort();
        var worker = new OutboxWorker(dispatcher(port), config(Duration.ZERO, Duration.ofSeconds(1)),
                OutboxWorkerObserver.noop(), Clock.systemUTC());
        var first = new Thread(worker::runOnce);
        first.start();
        assertTrue(port.entered.await(2, TimeUnit.SECONDS));

        var skipped = worker.runOnce();

        assertEquals(new OutboxDispatcher.DispatchResult(0, 0, 0, 0, 0), skipped);
        port.release.countDown();
        first.join(2000);
        assertFalse(first.isAlive());
    }

    @Test
    void scheduledWorkerContinuesAfterTransientPollFailureAndStopsGracefully() throws Exception {
        var calls = new AtomicInteger();
        var recovered = new CountDownLatch(1);
        var port = new FakePort() {
            @Override public List<ClaimedEvent> claim(ClaimRequest request) {
                if (calls.incrementAndGet() == 1) throw new IllegalStateException("database unavailable");
                recovered.countDown();
                return List.of();
            }
        };
        var worker = new OutboxWorker(dispatcher(port), config(Duration.ZERO, Duration.ofMillis(10)),
                OutboxWorkerObserver.noop(), Clock.systemUTC());

        worker.start();
        assertTrue(recovered.await(2, TimeUnit.SECONDS));
        worker.close();

        assertEquals(OutboxWorker.State.STOPPED, worker.health().state());
        assertTrue(calls.get() >= 2);
        assertThrows(IllegalStateException.class, worker::start);
    }

    @Test
    void observerFailureCannotBreakDelivery() {
        var port = new FakePort();
        var observer = new OutboxWorkerObserver() {
            @Override public void onCycleStarted(String workerId) { throw new IllegalStateException("metrics down"); }
            @Override public void onCycleCompleted(String workerId, OutboxDispatcher.DispatchResult result, long duration) {
                throw new IllegalStateException("tracing down");
            }
        };
        var worker = new OutboxWorker(dispatcher(port), config(Duration.ZERO, Duration.ofSeconds(1)),
                observer, Clock.systemUTC());

        assertEquals(1, worker.runOnce().published());
    }

    private static OutboxDispatcher dispatcher(OutboxDispatchPort port) {
        return new OutboxDispatcher(port, ignored -> {}, Clock.fixed(NOW, ZoneOffset.UTC),
                new OutboxDispatcher.RetryPolicy(Duration.ofSeconds(1), Duration.ofSeconds(10)), 5);
    }

    private static OutboxWorkerConfig config(Duration initialDelay, Duration pollInterval) {
        return new OutboxWorkerConfig("tenant-a", "company-a", "worker-a", 20,
                Duration.ofSeconds(30), initialDelay, pollInterval, Duration.ofSeconds(2));
    }

    private static class FakePort implements OutboxDispatchPort {
        @Override public List<ClaimedEvent> claim(ClaimRequest request) {
            return List.of(new ClaimedEvent("event-1", request.tenantId(), request.companyId(),
                    "AGGREGATE", "aggregate-1", 1, "ExampleEvent", 1, "{}", NOW, 1,
                    "00000000-0000-0000-0000-000000000001"));
        }
        @Override public boolean markPublished(String tenantId, String companyId, String eventId,
                                               String leaseToken, Instant at) { return true; }
        @Override public FailureDisposition markFailed(String tenantId, String companyId, String eventId,
                                                       String leaseToken, String error, Instant retryAt, int maxAttempts) {
            return FailureDisposition.RETRY_SCHEDULED;
        }
        @Override public boolean replayDeadLetter(String tenantId, String companyId, String eventId,
                                                  String actorRef, String reason, Instant at) { return false; }
    }

    private static final class BlockingPort extends FakePort {
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        @Override public List<ClaimedEvent> claim(ClaimRequest request) {
            entered.countDown();
            try {
                if (!release.await(2, TimeUnit.SECONDS)) throw new IllegalStateException("test timed out");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
            return super.claim(request);
        }
    }
}

package tech.kayys.numou.syirkah.application.outbox.transport.consumer;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import tech.kayys.numou.syirkah.application.outbox.transport.EventSchemaRegistry;
import tech.kayys.numou.syirkah.application.outbox.transport.ReceivedEvent;

class ConsumerRuntimeTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-30T00:00:00Z"), ZoneOffset.UTC);
    private final EventSchemaRegistry registry = EventSchemaRegistry.builder()
            .register("Known", 1, "application/json", body -> {
                if (body.length == 0) throw new IllegalArgumentException("empty");
            }).build();

    private ReceivedEvent event(String type) {
        return new ReceivedEvent("evt-1", "tenant-1", "company-1", "Aggregate", "agg-1",
                1, type, 1, Instant.parse("2026-12-29T00:00:00Z"), "application/json", new byte[]{1});
    }

    private ConsumerRuntimeConfig config() {
        return new ConsumerRuntimeConfig("consumer-test", 10, Duration.ofMillis(1),
                Duration.ofMillis(10), Duration.ofSeconds(1), Duration.ofSeconds(1));
    }

    private static class Delivery implements ConsumerEventSource.EventDelivery {
        final ReceivedEvent event;
        boolean acked;
        boolean retried;
        boolean quarantined;
        Delivery(ReceivedEvent event) { this.event = event; }
        public ReceivedEvent event() { return event; }
        public void acknowledge() { acked = true; }
        public void retry(Duration delay, String reason) { retried = true; }
        public void quarantine(String reason, Throwable failure) { quarantined = true; }
    }

    private static final class Source implements ConsumerEventSource {
        final Queue<Delivery> deliveries = new ArrayDeque<>();
        public EventDelivery receive(Duration timeout) { return deliveries.poll(); }
    }

    private ConsumerRuntime runtime(Source source, ConsumerEventProcessor processor) {
        return new ConsumerRuntime(source, registry, processor,
                ConsumerFailureClassifier.conservativeDefault(), config(),
                ConsumerRuntimeObserver.noop(), clock);
    }

    @Test
    void acknowledgesOnlyAfterProcessorReturns() {
        Source source = new Source();
        Delivery delivery = new Delivery(event("Known"));
        source.deliveries.add(delivery);
        AtomicInteger calls = new AtomicInteger();
        var runtime = runtime(source, validated -> {
            calls.incrementAndGet();
            assertFalse(delivery.acked);
            return ConsumerEventProcessor.ProcessingResult.APPLIED;
        });

        var result = runtime.runOnce();
        assertEquals(1, calls.get());
        assertTrue(delivery.acked);
        assertEquals(1, result.applied());
    }

    @Test
    void duplicateInboxResultIsAcknowledgedWithoutRepeatingBusinessSemantics() {
        Source source = new Source();
        Delivery delivery = new Delivery(event("Known"));
        source.deliveries.add(delivery);
        var runtime = runtime(source, validated -> ConsumerEventProcessor.ProcessingResult.DUPLICATE);

        var result = runtime.runOnce();
        assertTrue(delivery.acked);
        assertEquals(1, result.duplicates());
    }

    @Test
    void unknownSchemaIsQuarantinedAndNotProcessed() {
        Source source = new Source();
        Delivery delivery = new Delivery(event("Unknown"));
        source.deliveries.add(delivery);
        AtomicInteger calls = new AtomicInteger();
        var runtime = runtime(source, validated -> {
            calls.incrementAndGet();
            return ConsumerEventProcessor.ProcessingResult.APPLIED;
        });

        var result = runtime.runOnce();
        assertEquals(0, calls.get());
        assertTrue(delivery.quarantined);
        assertFalse(delivery.acked);
        assertEquals(1, result.quarantined());
    }

    @Test
    void transientHandlerFailureSchedulesRetryAndDoesNotAcknowledge() {
        Source source = new Source();
        Delivery delivery = new Delivery(event("Known"));
        source.deliveries.add(delivery);
        var runtime = runtime(source, validated -> { throw new IllegalStateException("database unavailable"); });

        var result = runtime.runOnce();
        assertTrue(delivery.retried);
        assertFalse(delivery.acked);
        assertEquals(1, result.retried());
    }

    @Test
    void permanentHandlerFailureIsQuarantined() {
        Source source = new Source();
        Delivery delivery = new Delivery(event("Known"));
        source.deliveries.add(delivery);
        var runtime = runtime(source, validated -> { throw new ConsumerFailureClassifier.PermanentConsumerFailureException("invalid business payload"); });

        var result = runtime.runOnce();
        assertTrue(delivery.quarantined);
        assertEquals(1, result.quarantined());
    }

    @Test
    void quarantinePersistenceFailureFallsBackToRetry() {
        Source source = new Source();
        Delivery delivery = new Delivery(event("Unknown")) {
            @Override public void quarantine(String reason, Throwable failure) {
                throw new IllegalStateException("quarantine store unavailable");
            }
        };
        source.deliveries.add(delivery);
        var runtime = runtime(source, validated -> ConsumerEventProcessor.ProcessingResult.APPLIED);

        var result = runtime.runOnce();
        assertTrue(delivery.retried);
        assertFalse(delivery.acked);
        assertEquals(1, result.retried());
    }

    @Test
    void observerFailureCannotBreakProcessing() {
        Source source = new Source();
        Delivery delivery = new Delivery(event("Known"));
        source.deliveries.add(delivery);
        ConsumerRuntimeObserver observer = new ConsumerRuntimeObserver() {
            @Override public void onDelivery(String id, DeliveryOutcome outcome) {
                throw new IllegalStateException("metrics down");
            }
        };
        var runtime = new ConsumerRuntime(source, registry,
                validated -> ConsumerEventProcessor.ProcessingResult.APPLIED,
                ConsumerFailureClassifier.conservativeDefault(), config(), observer, clock);

        assertEquals(1, runtime.runOnce().applied());
        assertTrue(delivery.acked);
    }

    @Test
    void startAndCloseHaveOneShotLifecycle() {
        Source source = new Source();
        var runtime = runtime(source, validated -> ConsumerEventProcessor.ProcessingResult.APPLIED);
        runtime.start();
        assertEquals(ConsumerRuntime.State.RUNNING, runtime.health().state());
        runtime.close();
        assertEquals(ConsumerRuntime.State.STOPPED, runtime.health().state());
        assertThrows(IllegalStateException.class, runtime::start);
    }
}

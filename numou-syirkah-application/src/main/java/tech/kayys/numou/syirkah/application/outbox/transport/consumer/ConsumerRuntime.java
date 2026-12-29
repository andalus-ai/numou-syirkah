package tech.kayys.numou.syirkah.application.outbox.transport.consumer;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import tech.kayys.numou.syirkah.application.outbox.transport.EventSchemaRegistry;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerFailureClassifier.FailureKind;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerRuntimeObserver.DeliveryOutcome;

/**
 * Broker-neutral pull consumer lifecycle. Business processing must return only
 * after its transactional inbox and business effects have committed.
 */
public final class ConsumerRuntime implements AutoCloseable {
    private final ConsumerEventSource source;
    private final EventSchemaRegistry schemas;
    private final ConsumerEventProcessor processor;
    private final ConsumerFailureClassifier classifier;
    private final ConsumerRuntimeConfig config;
    private final ConsumerRuntimeObserver observer;
    private final Clock clock;
    private final AtomicReference<State> state = new AtomicReference<>(State.NEW);
    private final AtomicBoolean cycleInProgress = new AtomicBoolean();
    private volatile ScheduledExecutorService executor;
    private volatile ScheduledFuture<?> scheduledTask;
    private volatile Instant lastStartedAt;
    private volatile Instant lastCompletedAt;
    private volatile Instant lastSuccessfulAt;
    private volatile String lastFailure;

    public ConsumerRuntime(ConsumerEventSource source, EventSchemaRegistry schemas,
                           ConsumerEventProcessor processor, ConsumerFailureClassifier classifier,
                           ConsumerRuntimeConfig config, ConsumerRuntimeObserver observer, Clock clock) {
        this.source = Objects.requireNonNull(source, "source");
        this.schemas = Objects.requireNonNull(schemas, "schemas");
        this.processor = Objects.requireNonNull(processor, "processor");
        this.classifier = Objects.requireNonNull(classifier, "classifier");
        this.config = Objects.requireNonNull(config, "config");
        this.observer = Objects.requireNonNull(observer, "observer");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public synchronized void start() {
        if (!state.compareAndSet(State.NEW, State.RUNNING))
            throw new IllegalStateException("consumer can only be started once; state=" + state.get());
        var created = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "syirkah-consumer-" + config.consumerId());
            thread.setDaemon(true);
            return thread;
        });
        executor = created;
        try {
            scheduledTask = created.scheduleWithFixedDelay(this::scheduledCycle, 0,
                    config.pollInterval().toMillis(), TimeUnit.MILLISECONDS);
            observe(() -> observer.onStarted(config.consumerId()));
        } catch (RuntimeException failure) {
            state.set(State.STOPPING);
            created.shutdownNow();
            state.set(State.STOPPED);
            throw failure;
        }
    }

    /** Runs at most batchSize deliveries; concurrent cycles are skipped. */
    public CycleResult runOnce() {
        if (state.get() == State.STOPPING || state.get() == State.STOPPED)
            throw new IllegalStateException("consumer is stopping or stopped");
        if (!cycleInProgress.compareAndSet(false, true))
            return new CycleResult(0, 0, 0, 0, true);

        long startedNanos = System.nanoTime();
        lastStartedAt = clock.instant();
        observe(() -> observer.onCycleStarted(config.consumerId()));
        int applied = 0, duplicates = 0, retried = 0, quarantined = 0;
        try {
            for (int i = 0; i < config.batchSize(); i++) {
                if (state.get() == State.STOPPING || state.get() == State.STOPPED) break;
                var delivery = source.receive(config.pollTimeout());
                if (delivery == null) break;
                DeliveryOutcome outcome = process(delivery);
                switch (outcome) {
                    case APPLIED -> applied++;
                    case DUPLICATE -> duplicates++;
                    case RETRY_SCHEDULED -> retried++;
                    case QUARANTINED -> quarantined++;
                }
                DeliveryOutcome observed = outcome;
                observe(() -> observer.onDelivery(config.consumerId(), observed));
            }
            var result = new CycleResult(applied, duplicates, retried, quarantined, false);
            lastCompletedAt = clock.instant();
            lastSuccessfulAt = lastCompletedAt;
            lastFailure = null;
            long duration = System.nanoTime() - startedNanos;
            observe(() -> observer.onCycleCompleted(config.consumerId(), result, duration));
            return result;
        } catch (RuntimeException failure) {
            lastFailure = safeMessage(failure);
            lastCompletedAt = clock.instant();
            long duration = System.nanoTime() - startedNanos;
            observe(() -> observer.onCycleFailed(config.consumerId(), failure, duration));
            throw failure;
        } catch (Exception failure) {
            lastFailure = safeMessage(failure);
            lastCompletedAt = clock.instant();
            long duration = System.nanoTime() - startedNanos;
            observe(() -> observer.onCycleFailed(config.consumerId(), failure, duration));
            throw new ConsumerRuntimeException("Consumer poll cycle failed", failure);
        } finally {
            cycleInProgress.set(false);
        }
    }

    private DeliveryOutcome process(ConsumerEventSource.EventDelivery delivery) throws Exception {
        var event = Objects.requireNonNull(delivery.event(), "delivery.event");
        try {
            var validated = schemas.validate(event);
            var result = Objects.requireNonNull(processor.process(validated), "processor result");
            // The processor contract requires inbox + business effects to be committed at this point.
            delivery.acknowledge();
            return result == ConsumerEventProcessor.ProcessingResult.DUPLICATE
                    ? DeliveryOutcome.DUPLICATE : DeliveryOutcome.APPLIED;
        } catch (Exception failure) {
            if (classifier.classify(failure) == FailureKind.PERMANENT) {
                try {
                    delivery.quarantine(safeMessage(failure), failure);
                    return DeliveryOutcome.QUARANTINED;
                } catch (Exception quarantineFailure) {
                    quarantineFailure.addSuppressed(failure);
                    delivery.retry(config.retryDelay(), "quarantine persistence failed");
                    return DeliveryOutcome.RETRY_SCHEDULED;
                }
            }
            delivery.retry(config.retryDelay(), safeMessage(failure));
            return DeliveryOutcome.RETRY_SCHEDULED;
        }
    }

    public HealthSnapshot health() {
        return new HealthSnapshot(state.get(), lastStartedAt, lastCompletedAt,
                lastSuccessfulAt, lastFailure, cycleInProgress.get());
    }

    private void scheduledCycle() {
        if (state.get() != State.RUNNING) return;
        try { runOnce(); } catch (RuntimeException ignored) {
            // A failed source poll must not cancel subsequent fixed-delay cycles.
        }
    }

    @Override
    public synchronized void close() {
        State current = state.get();
        if (current == State.STOPPED) return;
        if (current == State.NEW) {
            state.set(State.STOPPED);
            observe(() -> observer.onStopped(config.consumerId()));
            return;
        }
        if (!state.compareAndSet(State.RUNNING, State.STOPPING) && state.get() != State.STOPPING) return;
        if (scheduledTask != null) scheduledTask.cancel(false);
        var running = executor;
        if (running != null) {
            running.shutdown();
            try {
                if (!running.awaitTermination(config.shutdownTimeout().toMillis(), TimeUnit.MILLISECONDS)) {
                    running.shutdownNow();
                    running.awaitTermination(config.shutdownTimeout().toMillis(), TimeUnit.MILLISECONDS);
                }
            } catch (InterruptedException interrupted) {
                running.shutdownNow();
                Thread.currentThread().interrupt();
            }
        }
        state.set(State.STOPPED);
        observe(() -> observer.onStopped(config.consumerId()));
    }

    private void observe(Runnable callback) {
        try { callback.run(); } catch (RuntimeException ignored) { /* telemetry cannot alter delivery */ }
    }

    private static String safeMessage(Throwable failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) message = failure.getClass().getSimpleName();
        return message.length() <= 500 ? message : message.substring(0, 500);
    }

    public enum State { NEW, RUNNING, STOPPING, STOPPED }

    public record CycleResult(int applied, int duplicates, int retried, int quarantined, boolean skipped) {}

    public record HealthSnapshot(State state, Instant lastStartedAt, Instant lastCompletedAt,
                                 Instant lastSuccessfulAt, String lastFailure, boolean cycleInProgress) {
        public boolean healthy() {
            return state == State.RUNNING && lastFailure == null && lastSuccessfulAt != null;
        }
    }

    public static final class ConsumerRuntimeException extends RuntimeException {
        public ConsumerRuntimeException(String message, Throwable cause) { super(message, cause); }
    }
}

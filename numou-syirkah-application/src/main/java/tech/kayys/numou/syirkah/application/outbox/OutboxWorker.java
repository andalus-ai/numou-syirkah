package tech.kayys.numou.syirkah.application.outbox;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Single-process polling lifecycle for an outbox dispatcher.
 *
 * A worker is scoped to one tenant/company pair. Run multiple independently
 * configured workers for additional scopes or throughput; database claims and
 * leases coordinate competing instances safely.
 */
public final class OutboxWorker implements AutoCloseable {
    private final OutboxDispatcher dispatcher;
    private final OutboxWorkerConfig config;
    private final OutboxWorkerObserver observer;
    private final Clock clock;
    private final AtomicReference<State> state = new AtomicReference<>(State.NEW);
    private final AtomicBoolean cycleInProgress = new AtomicBoolean();
    private volatile ScheduledExecutorService executor;
    private volatile ScheduledFuture<?> scheduledTask;
    private volatile Instant lastStartedAt;
    private volatile Instant lastCompletedAt;
    private volatile Instant lastSuccessfulAt;
    private volatile String lastFailure;
    private volatile OutboxDispatcher.DispatchResult lastResult;

    public OutboxWorker(OutboxDispatcher dispatcher, OutboxWorkerConfig config,
                        OutboxWorkerObserver observer, Clock clock) {
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
        this.config = Objects.requireNonNull(config, "config");
        this.observer = Objects.requireNonNull(observer, "observer");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Starts polling once. Repeated starts are rejected rather than silently duplicated. */
    public synchronized void start() {
        if (!state.compareAndSet(State.NEW, State.RUNNING))
            throw new IllegalStateException("worker can only be started once; current state=" + state.get());
        var created = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "syirkah-outbox-" + config.workerId());
            thread.setDaemon(true);
            return thread;
        });
        executor = created;
        try {
            scheduledTask = created.scheduleWithFixedDelay(
                    this::scheduledCycle,
                    config.initialDelay().toMillis(),
                    config.pollInterval().toMillis(),
                    TimeUnit.MILLISECONDS);
            observe(() -> observer.onWorkerStarted(config.workerId()));
        } catch (RuntimeException failure) {
            state.set(State.STOPPING);
            created.shutdownNow();
            state.set(State.STOPPED);
            throw failure;
        }
    }

    /**
     * Executes one deterministic cycle. Useful for managed schedulers and tests.
     * Concurrent invocations are skipped; the scheduled poller never overlaps itself.
     */
    public OutboxDispatcher.DispatchResult runOnce() {
        if (state.get() == State.STOPPING || state.get() == State.STOPPED)
            throw new IllegalStateException("worker is stopping or stopped");
        if (!cycleInProgress.compareAndSet(false, true)) {
            observe(() -> observer.onCycleSkipped(config.workerId()));
            return new OutboxDispatcher.DispatchResult(0, 0, 0, 0, 0);
        }
        long startedNanos = System.nanoTime();
        lastStartedAt = clock.instant();
        observe(() -> observer.onCycleStarted(config.workerId()));
        try {
            var result = dispatcher.dispatch(new OutboxDispatchPort.ClaimRequest(
                    config.tenantId(), config.companyId(), config.workerId(),
                    config.batchSize(), config.leaseDuration()));
            lastResult = result;
            lastFailure = null;
            lastCompletedAt = clock.instant();
            lastSuccessfulAt = lastCompletedAt;
            long duration = System.nanoTime() - startedNanos;
            observe(() -> observer.onCycleCompleted(config.workerId(), result, duration));
            return result;
        } catch (RuntimeException failure) {
            lastFailure = safeMessage(failure);
            lastCompletedAt = clock.instant();
            long duration = System.nanoTime() - startedNanos;
            observe(() -> observer.onCycleFailed(config.workerId(), failure, duration));
            throw failure;
        } finally {
            cycleInProgress.set(false);
        }
    }

    public HealthSnapshot health() {
        return new HealthSnapshot(state.get(), lastStartedAt, lastCompletedAt,
                lastSuccessfulAt, lastFailure, lastResult, cycleInProgress.get());
    }

    private void scheduledCycle() {
        if (state.get() != State.RUNNING) return;
        try {
            runOnce();
        } catch (RuntimeException ignored) {
            // A failed poll must not cancel future fixed-delay executions.
        }
    }

    @Override
    public synchronized void close() {
        State current = state.get();
        if (current == State.STOPPED) return;
        if (current == State.NEW) {
            state.set(State.STOPPED);
            observe(() -> observer.onWorkerStopped(config.workerId()));
            return;
        }
        if (!state.compareAndSet(State.RUNNING, State.STOPPING)
                && state.get() != State.STOPPING) return;

        var task = scheduledTask;
        if (task != null) task.cancel(false);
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
        observe(() -> observer.onWorkerStopped(config.workerId()));
    }

    private void observe(Runnable callback) {
        try { callback.run(); } catch (RuntimeException ignored) {
            // Observability must never change delivery semantics.
        }
    }

    private static String safeMessage(RuntimeException failure) {
        String message = failure.getMessage();
        if (message == null || message.isBlank()) message = failure.getClass().getSimpleName();
        return message.length() <= 500 ? message : message.substring(0, 500);
    }

    public enum State { NEW, RUNNING, STOPPING, STOPPED }

    public record HealthSnapshot(State state, Instant lastStartedAt, Instant lastCompletedAt,
                                 Instant lastSuccessfulAt, String lastFailure,
                                 OutboxDispatcher.DispatchResult lastResult, boolean cycleInProgress) {
        public boolean healthy() {
            return state == State.RUNNING && lastFailure == null && lastSuccessfulAt != null;
        }
    }
}

package tech.kayys.numou.syirkah.application.outbox;

/**
 * Dependency-free observability seam. Implementations may bridge these callbacks
 * to Micrometer, OpenTelemetry, logs or platform health registries.
 *
 * Implementations must avoid event IDs, tenant IDs and company IDs as metric labels.
 */
public interface OutboxWorkerObserver {
    default void onWorkerStarted(String workerId) {}
    default void onWorkerStopped(String workerId) {}
    default void onCycleStarted(String workerId) {}
    default void onCycleCompleted(String workerId, OutboxDispatcher.DispatchResult result, long durationNanos) {}
    default void onCycleFailed(String workerId, RuntimeException failure, long durationNanos) {}
    default void onCycleSkipped(String workerId) {}

    static OutboxWorkerObserver noop() {
        return new OutboxWorkerObserver() {};
    }
}

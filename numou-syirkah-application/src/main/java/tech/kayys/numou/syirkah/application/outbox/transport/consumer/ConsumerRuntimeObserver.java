package tech.kayys.numou.syirkah.application.outbox.transport.consumer;

/** Dependency-free observability hooks. Use bounded outcome names, never event IDs as metric labels. */
public interface ConsumerRuntimeObserver {
    default void onStarted(String consumerId) {}
    default void onStopped(String consumerId) {}
    default void onCycleStarted(String consumerId) {}
    default void onCycleCompleted(String consumerId, ConsumerRuntime.CycleResult result, long durationNanos) {}
    default void onCycleFailed(String consumerId, Throwable failure, long durationNanos) {}
    default void onDelivery(String consumerId, DeliveryOutcome outcome) {}

    static ConsumerRuntimeObserver noop() { return new ConsumerRuntimeObserver() {}; }

    enum DeliveryOutcome { APPLIED, DUPLICATE, RETRY_SCHEDULED, QUARANTINED }
}

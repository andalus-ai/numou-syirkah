package tech.kayys.numou.syirkah.application.governance;

import java.util.Objects;

/**
 * Broker-facing application entry point. The decoder is an explicit, strict
 * schema adapter; unknown event types and versions are never guessed.
 * A broker adapter acknowledges only after this method returns successfully.
 */
public final class GovernanceDecisionConsumer {
    public static final String EVENT_TYPE = "GovernanceDecisionRecorded";
    public static final int SCHEMA_VERSION = 1;

    private final GovernanceDecisionEventDecoder decoder;
    private final GovernanceDecisionProjectionUseCase projection;

    public GovernanceDecisionConsumer(GovernanceDecisionEventDecoder decoder,
                                      GovernanceDecisionProjectionUseCase projection) {
        this.decoder = Objects.requireNonNull(decoder, "decoder");
        this.projection = Objects.requireNonNull(projection, "projection");
    }

    public GovernanceDecisionProjectionUseCase.ProjectionResult onMessage(
            String eventType, int schemaVersion, byte[] payload) throws Exception {
        if (!EVENT_TYPE.equals(eventType) || schemaVersion != SCHEMA_VERSION)
            throw new UnsupportedGovernanceEventException(eventType, schemaVersion);
        Objects.requireNonNull(payload, "payload");
        GovernanceDecisionEvent event = Objects.requireNonNull(decoder.decodeV1(payload), "decoded event");
        return projection.project(event);
    }

    /** Useful for trusted in-process adapters and focused application tests. */
    public GovernanceDecisionProjectionUseCase.ProjectionResult onDecision(GovernanceDecisionEvent event) {
        return projection.project(event);
    }

    public static final class UnsupportedGovernanceEventException extends RuntimeException {
        public UnsupportedGovernanceEventException(String eventType, int version) {
            super("Unsupported Governance event schema: " + eventType + " v" + version);
        }
    }
}

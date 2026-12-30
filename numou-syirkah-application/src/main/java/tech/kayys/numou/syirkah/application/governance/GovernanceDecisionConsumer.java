package tech.kayys.numou.syirkah.application.governance;

import java.util.Objects;

/**
 * Broker-facing application entry point. Transport adapters decode the
 * versioned Governance JSON envelope into this bounded contract and acknowledge
 * the broker message only after project() returns.
 */
public final class GovernanceDecisionConsumer {
    private final GovernanceDecisionProjectionUseCase projection;

    public GovernanceDecisionConsumer(GovernanceDecisionProjectionUseCase projection) {
        this.projection = Objects.requireNonNull(projection, "projection");
    }

    public GovernanceDecisionProjectionUseCase.ProjectionResult onDecision(GovernanceDecisionEvent event) {
        return projection.project(event);
    }
}

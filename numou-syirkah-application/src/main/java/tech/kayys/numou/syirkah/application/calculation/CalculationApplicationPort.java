package tech.kayys.numou.syirkah.application.calculation;

/**
 * Applies exact approved allocations to the Syirkah partner subledger.
 * Implementations must be durable, tenant-scoped, idempotent and transactional.
 */
public interface CalculationApplicationPort {
    ApplyCalculationResult apply(ApplyCalculationSnapshot command);

    sealed interface ApplyCalculationResult permits Applied, AlreadyApplied, Conflict {
        String applicationId();
    }

    enum ConflictReason { IDEMPOTENCY_KEY_REUSED }

    record Conflict(String applicationId, ConflictReason reason) implements ApplyCalculationResult {
        public Conflict {
            if (applicationId == null || applicationId.isBlank()) throw new IllegalArgumentException("applicationId is required");
            if (reason == null) throw new IllegalArgumentException("reason is required");
        }
    }

    record Applied(String applicationId, long aggregateSequence) implements ApplyCalculationResult {
        public Applied {
            if (applicationId == null || applicationId.isBlank()) throw new IllegalArgumentException("applicationId is required");
            if (aggregateSequence < 1) throw new IllegalArgumentException("aggregateSequence must be positive");
        }
    }

    record AlreadyApplied(String applicationId, long aggregateSequence) implements ApplyCalculationResult {
        public AlreadyApplied {
            if (applicationId == null || applicationId.isBlank()) throw new IllegalArgumentException("applicationId is required");
            if (aggregateSequence < 1) throw new IllegalArgumentException("aggregateSequence must be positive");
        }
    }
}

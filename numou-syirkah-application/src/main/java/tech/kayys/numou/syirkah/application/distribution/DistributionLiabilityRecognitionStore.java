package tech.kayys.numou.syirkah.application.distribution;

import java.util.List;

/** Atomic persistence boundary for recognizing partner distribution liabilities. */
@FunctionalInterface
public interface DistributionLiabilityRecognitionStore {
    RecognitionReceipt recognize(RecognitionCommand command);

    record RecognitionCommand(
            String tenantId, String companyId, String agreementId,
            String currencyCode, int currencyScale, long expectedLastSequence,
            String idempotencyKey, String requestFingerprint, String eventId,
            java.time.Instant occurredAt, String correlationId, String causationId,
            String distributionDecisionId, String approvalEvidenceReference,
            List<EntitlementAllocation> allocations) {
        public RecognitionCommand {
            allocations = List.copyOf(allocations);
            if (allocations.isEmpty()) throw new IllegalArgumentException("at least one entitlement allocation is required");
        }
    }

    record EntitlementAllocation(String entitlementMovementId, String partyId,
                                 java.math.BigDecimal liabilityAmount,
                                 java.math.BigDecimal retainedAmount) {}

    record RecognitionReceipt(String eventId, long firstSequence, long lastSequence,
                              int recognizedEntitlements, int retainedEntitlements,
                              boolean replayed) {}
}

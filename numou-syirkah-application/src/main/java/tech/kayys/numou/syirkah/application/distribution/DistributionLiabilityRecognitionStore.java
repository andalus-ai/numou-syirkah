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
            tenantId = required(tenantId, "tenantId");
            companyId = required(companyId, "companyId");
            agreementId = required(agreementId, "agreementId");
            currencyCode = required(currencyCode, "currencyCode").toUpperCase(java.util.Locale.ROOT);
            if (!currencyCode.matches("[A-Z]{3}") || currencyScale < 0 || currencyScale > 9 || expectedLastSequence < 0)
                throw new IllegalArgumentException("invalid currency, scale or expected sequence");
            idempotencyKey = required(idempotencyKey, "idempotencyKey");
            requestFingerprint = required(requestFingerprint, "requestFingerprint").toLowerCase(java.util.Locale.ROOT);
            if (!requestFingerprint.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("requestFingerprint must be SHA-256 hex");
            eventId = required(eventId, "eventId");
            java.util.Objects.requireNonNull(occurredAt, "occurredAt");
            correlationId = required(correlationId, "correlationId");
            causationId = required(causationId, "causationId");
            distributionDecisionId = required(distributionDecisionId, "distributionDecisionId");
            approvalEvidenceReference = required(approvalEvidenceReference, "approvalEvidenceReference");
            if (eventId.length() > 128 || idempotencyKey.length() > 256)
                throw new IllegalArgumentException("eventId or idempotencyKey exceeds persistence limit");
            if (!eventId.equals("syirkah-distribution-event-" + requestFingerprint))
                throw new IllegalArgumentException("eventId must be deterministically derived from requestFingerprint");
            allocations = List.copyOf(java.util.Objects.requireNonNull(allocations, "allocations")).stream()
                    .sorted(java.util.Comparator.comparing(EntitlementAllocation::entitlementMovementId)).toList();
            if (allocations.isEmpty()) throw new IllegalArgumentException("at least one entitlement allocation is required");
            if (allocations.stream().map(EntitlementAllocation::entitlementMovementId).distinct().count() != allocations.size())
                throw new IllegalArgumentException("an entitlement may appear only once per command");
        }
        private static String required(String value, String name) {
            java.util.Objects.requireNonNull(value, name);
            if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
            return value.trim();
        }
    }

    record EntitlementAllocation(String entitlementMovementId, String partyId,
                                 java.math.BigDecimal liabilityAmount,
                                 java.math.BigDecimal retainedAmount) {
        public EntitlementAllocation {
            java.util.Objects.requireNonNull(entitlementMovementId, "entitlementMovementId");
            java.util.Objects.requireNonNull(partyId, "partyId");
            if (entitlementMovementId.isBlank() || partyId.isBlank())
                throw new IllegalArgumentException("entitlementMovementId and partyId must not be blank");
            entitlementMovementId = entitlementMovementId.trim();
            partyId = partyId.trim();
            java.util.Objects.requireNonNull(liabilityAmount, "liabilityAmount");
            java.util.Objects.requireNonNull(retainedAmount, "retainedAmount");
            if (liabilityAmount.signum() < 0 || retainedAmount.signum() < 0
                    || liabilityAmount.add(retainedAmount).signum() <= 0)
                throw new IllegalArgumentException("liability and retained amounts must be non-negative and not both zero");
        }
    }

    record RecognitionReceipt(String eventId, long firstSequence, long lastSequence,
                              int recognizedEntitlements, int retainedEntitlements,
                              boolean replayed) {}
}

package tech.kayys.numou.syirkah.application.finance;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

/**
 * Outbound port to the canonical Finance posting capability.
 *
 * Syirkah supplies approved economic facts; Finance owns account mapping,
 * journal construction, period validation, balancing and journal persistence.
 * This contract intentionally has no dependency on Finance domain classes.
 */
@FunctionalInterface
public interface FinancePostingPort {

    PostingReceipt post(PostingIntent intent);

    record PostingIntent(
            String tenantId,
            String companyId,
            String idempotencyKey,
            String sourceEventId,
            String agreementId,
            int agreementRevision,
            String closeId,
            String calculationId,
            String calculationHash,
            long aggregateSequence,
            String currencyCode,
            int currencyScale,
            List<EconomicFact> facts,
            Instant occurredAt,
            String correlationId,
            String causationId) {
        public PostingIntent {
            required(tenantId, "tenantId");
            required(companyId, "companyId");
            required(idempotencyKey, "idempotencyKey");
            required(sourceEventId, "sourceEventId");
            required(agreementId, "agreementId");
            if (agreementRevision < 1) throw new IllegalArgumentException("agreementRevision must be positive");
            required(closeId, "closeId");
            required(calculationId, "calculationId");
            required(calculationHash, "calculationHash");
            if (!calculationHash.matches("[0-9a-f]{64}"))
                throw new IllegalArgumentException("calculationHash must be a lowercase SHA-256 hex digest");
            if (aggregateSequence < 1) throw new IllegalArgumentException("aggregateSequence must be positive");
            required(currencyCode, "currencyCode");
            if (!currencyCode.matches("[A-Z]{3}"))
                throw new IllegalArgumentException("currencyCode must be an ISO-style uppercase three-letter code");
            if (currencyScale < 0 || currencyScale > 9)
                throw new IllegalArgumentException("currencyScale must be between 0 and 9");
            facts = List.copyOf(Objects.requireNonNull(facts, "facts"));
            if (facts.isEmpty()) throw new IllegalArgumentException("facts must not be empty");
            Objects.requireNonNull(occurredAt, "occurredAt");
        }
    }

    /**
     * An economic fact, not a debit/credit line. Finance resolves accounts and
     * creates balanced journal lines using its own chart of accounts and policy.
     */
    record EconomicFact(
            String factId,
            String partyId,
            FactKind kind,
            BigDecimal amount,
            String sourceMovementId) {
        public EconomicFact {
            required(factId, "factId");
            required(partyId, "partyId");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(amount, "amount");
            if (amount.signum() <= 0) throw new IllegalArgumentException("amount must be a positive magnitude");
            required(sourceMovementId, "sourceMovementId");
        }
    }

    enum FactKind {
        CAPITAL_CONTRIBUTION,
        CAPITAL_RETURN,
        PROFIT_ENTITLEMENT,
        LOSS_ALLOCATION,
        PROFIT_DISTRIBUTION_ENTITLEMENT,
        PROFIT_DISTRIBUTION_SETTLEMENT,
        PARTNER_LIABILITY_RECOGNITION,
        PARTNER_LIABILITY_SETTLEMENT,
        LIQUIDATION_PROCEEDS_ALLOCATION
    }

    record PostingReceipt(
            String journalEntryId,
            PostingStatus status,
            Instant postedAt,
            String rejectionCode) {
        public PostingReceipt {
            Objects.requireNonNull(status, "status");
            if (status == PostingStatus.POSTED || status == PostingStatus.ALREADY_POSTED) {
                required(journalEntryId, "journalEntryId");
                Objects.requireNonNull(postedAt, "postedAt");
                if (rejectionCode != null)
                    throw new IllegalArgumentException("successful receipt must not contain rejectionCode");
            } else if (rejectionCode == null || rejectionCode.isBlank()) {
                throw new IllegalArgumentException("rejected receipt requires rejectionCode");
            }
        }
    }

    enum PostingStatus {
        POSTED,
        ALREADY_POSTED,
        REJECTED
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}

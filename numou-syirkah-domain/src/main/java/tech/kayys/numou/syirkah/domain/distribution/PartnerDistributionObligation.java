package tech.kayys.numou.syirkah.domain.distribution;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * A recognized amount contractually payable to one partner after an authorized
 * distribution decision. It is deliberately distinct from a profit entitlement,
 * a Finance journal, a payment instruction, and a cash settlement.
 *
 * <p>The aggregate is immutable. Every settlement is an externally confirmed
 * fact supplied by a trusted settlement adapter; this type never initiates a
 * transfer or assumes that recognition means cash is available.</p>
 */
public record PartnerDistributionObligation(
        String obligationId,
        String tenantId,
        String companyId,
        String agreementId,
        int agreementRevision,
        String partyId,
        String sourceCalculationId,
        String sourceCalculationHash,
        String distributionDecisionId,
        String periodRef,
        BigDecimal recognizedAmount,
        String currencyCode,
        int currencyScale,
        Instant recognizedAt,
        Instant dueAt,
        List<Settlement> settlements,
        Cancellation cancellation) {

    public PartnerDistributionObligation {
        obligationId = required(obligationId, "obligationId");
        tenantId = required(tenantId, "tenantId");
        companyId = required(companyId, "companyId");
        agreementId = required(agreementId, "agreementId");
        if (agreementRevision < 1) throw new IllegalArgumentException("agreementRevision must be positive");
        partyId = required(partyId, "partyId");
        sourceCalculationId = required(sourceCalculationId, "sourceCalculationId");
        sourceCalculationHash = hash(sourceCalculationHash, "sourceCalculationHash");
        distributionDecisionId = required(distributionDecisionId, "distributionDecisionId");
        periodRef = required(periodRef, "periodRef");
        recognizedAmount = amount(recognizedAmount, currencyScale, "recognizedAmount");
        currencyCode = required(currencyCode, "currencyCode").toUpperCase(Locale.ROOT);
        if (!currencyCode.matches("[A-Z]{3}")) throw new IllegalArgumentException("currencyCode must be ISO-4217 form");
        Objects.requireNonNull(recognizedAt, "recognizedAt");
        if (dueAt != null && dueAt.isBefore(recognizedAt)) throw new IllegalArgumentException("dueAt cannot precede recognition");
        settlements = List.copyOf(Objects.requireNonNull(settlements, "settlements"));
        Set<String> ids = new HashSet<>();
        Set<String> externalReferences = new HashSet<>();
        BigDecimal settled = zero(currencyScale);
        for (Settlement settlement : settlements) {
            Objects.requireNonNull(settlement, "settlement");
            if (!ids.add(settlement.settlementId())) throw new IllegalArgumentException("duplicate settlement ID");
            if (!externalReferences.add(settlement.externalReference()))
                throw new IllegalArgumentException("duplicate external settlement reference");
            if (!currencyCode.equals(settlement.currencyCode()) || currencyScale != settlement.currencyScale())
                throw new IllegalArgumentException("settlement currency must match obligation");
            if (settlement.settledAt().isBefore(recognizedAt))
                throw new IllegalArgumentException("settlement cannot precede obligation recognition");
            settled = settled.add(settlement.amount());
        }
        if (settled.compareTo(recognizedAmount) > 0)
            throw new IllegalArgumentException("settlements cannot exceed recognized obligation");
        if (cancellation != null && !settlements.isEmpty())
            throw new IllegalArgumentException("an obligation with settlements cannot be cancelled");
        if (cancellation != null && cancellation.cancelledAt().isBefore(recognizedAt))
            throw new IllegalArgumentException("cancellation cannot precede recognition");
    }

    public static PartnerDistributionObligation recognize(
            String obligationId, String tenantId, String companyId, String agreementId,
            int agreementRevision, String partyId, String sourceCalculationId,
            String sourceCalculationHash, String distributionDecisionId, String periodRef,
            BigDecimal amount, String currencyCode, int currencyScale,
            Instant recognizedAt, Instant dueAt) {
        return new PartnerDistributionObligation(obligationId, tenantId, companyId, agreementId,
                agreementRevision, partyId, sourceCalculationId, sourceCalculationHash,
                distributionDecisionId, periodRef, amount, currencyCode, currencyScale,
                recognizedAt, dueAt, List.of(), null);
    }

    /** Adds a confirmed settlement. Replaying the same ID and content is idempotent. */
    public PartnerDistributionObligation settle(Settlement settlement) {
        Objects.requireNonNull(settlement, "settlement");
        for (Settlement existing : settlements) {
            if (existing.settlementId().equals(settlement.settlementId())) {
                if (existing.equals(settlement)) return this;
                throw new IllegalStateException("settlement ID was reused with different content");
            }
        }
        if (cancellation != null) throw new IllegalStateException("cancelled obligation cannot be settled");
        if (!currencyCode.equals(settlement.currencyCode()) || currencyScale != settlement.currencyScale())
            throw new IllegalArgumentException("settlement currency must match obligation");
        if (settlement.settledAt().isBefore(recognizedAt))
            throw new IllegalArgumentException("settlement cannot precede obligation recognition");
        if (settledAmount().add(settlement.amount()).compareTo(recognizedAmount) > 0)
            throw new IllegalArgumentException("settlement exceeds outstanding obligation");
        var next = new java.util.ArrayList<>(settlements);
        next.add(settlement);
        return new PartnerDistributionObligation(obligationId, tenantId, companyId, agreementId,
                agreementRevision, partyId, sourceCalculationId, sourceCalculationHash,
                distributionDecisionId, periodRef, recognizedAmount, currencyCode, currencyScale,
                recognizedAt, dueAt, next, null);
    }

    /** Cancellation is only allowed before any settlement has been confirmed. */
    public PartnerDistributionObligation cancel(String cancellationId, String reason, Instant cancelledAt) {
        if (!settlements.isEmpty()) throw new IllegalStateException("partially or fully settled obligation cannot be cancelled");
        if (cancellation != null) {
            if (cancellation.cancellationId().equals(cancellationId)
                    && cancellation.reason().equals(reason)
                    && cancellation.cancelledAt().equals(cancelledAt)) return this;
            throw new IllegalStateException("obligation is already cancelled");
        }
        Objects.requireNonNull(cancelledAt, "cancelledAt");
        if (cancelledAt.isBefore(recognizedAt)) throw new IllegalArgumentException("cancellation cannot precede recognition");
        return new PartnerDistributionObligation(obligationId, tenantId, companyId, agreementId,
                agreementRevision, partyId, sourceCalculationId, sourceCalculationHash,
                distributionDecisionId, periodRef, recognizedAmount, currencyCode, currencyScale,
                recognizedAt, dueAt, settlements, new Cancellation(cancellationId, reason, cancelledAt));
    }

    public BigDecimal settledAmount() {
        return settlements.stream().map(Settlement::amount).reduce(zero(currencyScale), BigDecimal::add);
    }

    public BigDecimal outstandingAmount() {
        return cancellation == null ? recognizedAmount.subtract(settledAmount()) : zero(currencyScale);
    }

    public Status status() {
        if (cancellation != null) return Status.CANCELLED;
        if (settledAmount().signum() == 0) return Status.OPEN;
        return outstandingAmount().signum() == 0 ? Status.SETTLED : Status.PARTIALLY_SETTLED;
    }

    public enum Status { OPEN, PARTIALLY_SETTLED, SETTLED, CANCELLED }

    public record Settlement(
            String settlementId, String externalReference, BigDecimal amount,
            String currencyCode, int currencyScale, Instant settledAt) {
        public Settlement {
            settlementId = required(settlementId, "settlementId");
            externalReference = required(externalReference, "externalReference");
            amount = PartnerDistributionObligation.amount(amount, currencyScale, "amount");
            currencyCode = required(currencyCode, "currencyCode").toUpperCase(Locale.ROOT);
            if (!currencyCode.matches("[A-Z]{3}")) throw new IllegalArgumentException("currencyCode must be ISO-4217 form");
            Objects.requireNonNull(settledAt, "settledAt");
        }
    }

    public record Cancellation(String cancellationId, String reason, Instant cancelledAt) {
        public Cancellation {
            cancellationId = required(cancellationId, "cancellationId");
            reason = required(reason, "reason");
            Objects.requireNonNull(cancelledAt, "cancelledAt");
        }
    }

    private static BigDecimal amount(BigDecimal value, int scale, String name) {
        Objects.requireNonNull(value, name);
        if (scale < 0 || scale > 9) throw new IllegalArgumentException("currencyScale must be between 0 and 9");
        if (value.signum() <= 0) throw new IllegalArgumentException(name + " must be positive");
        try { return value.setScale(scale, RoundingMode.UNNECESSARY); }
        catch (ArithmeticException ex) { throw new IllegalArgumentException(name + " exceeds currency precision", ex); }
    }

    private static BigDecimal zero(int scale) { return BigDecimal.ZERO.setScale(scale); }
    private static String hash(String value, String name) {
        String normalized = required(value, name).toLowerCase(Locale.ROOT);
        if (!normalized.matches("[0-9a-f]{64}")) throw new IllegalArgumentException(name + " must be SHA-256 hex");
        return normalized;
    }
    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.trim();
    }
}

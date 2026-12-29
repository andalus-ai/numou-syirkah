package tech.kayys.numou.syirkah.domain.calculation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable, policy-bound calculation artifact. It contains no persistence,
 * approval workflow, journal or payment behavior.
 */
public record CalculationSnapshot(
        String tenantId,
        String companyId,
        String calculationId,
        String agreementId,
        int agreementRevision,
        String sourceCloseId,
        LocalDate periodStart,
        LocalDate periodEnd,
        Instant sourceCutoffAt,
        String algorithmId,
        String algorithmVersion,
        String shariaPolicyId,
        String shariaPolicyVersion,
        String currencyCode,
        int currencyScale,
        BigDecimal netResult,
        ResultType resultType,
        LossClassification lossClassification,
        List<AllocationLine> allocations,
        List<String> evidenceRefs,
        String contentHash) {

    public enum ResultType {
        PROFIT, LOSS, BREAK_EVEN, RESPONSIBILITY_REVIEW_REQUIRED, POLICY_REVIEW_REQUIRED
    }

    public enum LossClassification {
        NONE, ORDINARY_BUSINESS, FORCE_MAJEURE, NEGLIGENCE, MISCONDUCT, DISPUTED
    }

    public record AllocationLine(String partyId, BigDecimal amount, String allocationBasis, String allocationRatio) {
        public AllocationLine {
            partyId = required(partyId, "partyId");
            Objects.requireNonNull(amount, "amount");
            if (amount.signum() < 0) throw new IllegalArgumentException("allocation amount must not be negative");
            allocationBasis = required(allocationBasis, "allocationBasis");
            allocationRatio = required(allocationRatio, "allocationRatio");
        }
    }

    public CalculationSnapshot {
        tenantId = required(tenantId, "tenantId");
        companyId = required(companyId, "companyId");
        calculationId = required(calculationId, "calculationId");
        agreementId = required(agreementId, "agreementId");
        if (agreementRevision < 1) throw new IllegalArgumentException("agreementRevision must be positive");
        sourceCloseId = required(sourceCloseId, "sourceCloseId");
        Objects.requireNonNull(periodStart, "periodStart");
        Objects.requireNonNull(periodEnd, "periodEnd");
        if (periodEnd.isBefore(periodStart)) throw new IllegalArgumentException("periodEnd precedes periodStart");
        Objects.requireNonNull(sourceCutoffAt, "sourceCutoffAt");
        algorithmId = required(algorithmId, "algorithmId");
        algorithmVersion = required(algorithmVersion, "algorithmVersion");
        shariaPolicyId = required(shariaPolicyId, "shariaPolicyId");
        shariaPolicyVersion = required(shariaPolicyVersion, "shariaPolicyVersion");
        currencyCode = required(currencyCode, "currencyCode").toUpperCase(Locale.ROOT);
        if (!currencyCode.matches("[A-Z]{3}")) throw new IllegalArgumentException("currencyCode must be ISO-4217 form");
        if (currencyScale < 0 || currencyScale > 9) throw new IllegalArgumentException("currencyScale must be between 0 and 9");
        Objects.requireNonNull(netResult, "netResult");
        netResult = exactScale(netResult, currencyScale, "netResult");
        Objects.requireNonNull(resultType, "resultType");
        Objects.requireNonNull(lossClassification, "lossClassification");
        allocations = Objects.requireNonNull(allocations, "allocations").stream()
                .map(line -> new AllocationLine(line.partyId(), exactScale(line.amount(), currencyScale, "allocation"), line.allocationBasis(), line.allocationRatio()))
                .sorted(Comparator.comparing(AllocationLine::partyId)).toList();
        evidenceRefs = Objects.requireNonNull(evidenceRefs, "evidenceRefs").stream()
                .map(ref -> required(ref, "evidenceRef")).distinct().sorted().toList();
        Set<String> partyIds = new HashSet<>();
        for (AllocationLine line : allocations) {
            if (!partyIds.add(line.partyId())) throw new IllegalArgumentException("duplicate party allocation: " + line.partyId());
        }
        validateAllocation(resultType, lossClassification, netResult, allocations, currencyScale);
        contentHash = required(contentHash, "contentHash").toLowerCase(Locale.ROOT);
        if (!contentHash.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("contentHash must be a SHA-256 hex digest");
    }

    public boolean hasValidContentHash() {
        return contentHash.equals(computeContentHash());
    }

    /** Computes the hash over deterministic, versioned, length-prefixed UTF-8 fields. */
    public String computeContentHash() {
        StringBuilder canonical = new StringBuilder();
        append(canonical, "syirkah-calculation:v1");
        append(canonical, tenantId);
        append(canonical, companyId);
        append(canonical, calculationId);
        append(canonical, agreementId);
        append(canonical, Integer.toString(agreementRevision));
        append(canonical, sourceCloseId);
        append(canonical, periodStart.toString());
        append(canonical, periodEnd.toString());
        append(canonical, sourceCutoffAt.toString());
        append(canonical, algorithmId);
        append(canonical, algorithmVersion);
        append(canonical, shariaPolicyId);
        append(canonical, shariaPolicyVersion);
        append(canonical, currencyCode);
        append(canonical, Integer.toString(currencyScale));
        append(canonical, netResult.toPlainString());
        append(canonical, resultType.name());
        append(canonical, lossClassification.name());
        append(canonical, Integer.toString(allocations.size()));
        for (AllocationLine line : allocations) {
            append(canonical, line.partyId());
            append(canonical, line.amount().toPlainString());
            append(canonical, line.allocationBasis());
            append(canonical, line.allocationRatio());
        }
        append(canonical, Integer.toString(evidenceRefs.size()));
        evidenceRefs.forEach(ref -> append(canonical, ref));
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void append(StringBuilder target, String value) {
        int byteLength = value.getBytes(StandardCharsets.UTF_8).length;
        target.append(byteLength).append(':').append(value);
    }

    public static CalculationSnapshot create(
            String tenantId, String companyId, String calculationId, String agreementId, int agreementRevision, String sourceCloseId,
            LocalDate periodStart, LocalDate periodEnd, Instant sourceCutoffAt,
            String algorithmId, String algorithmVersion, String shariaPolicyId, String shariaPolicyVersion,
            String currencyCode, int currencyScale, BigDecimal netResult, ResultType resultType,
            LossClassification lossClassification, List<AllocationLine> allocations, List<String> evidenceRefs) {
        CalculationSnapshot unhashed = new CalculationSnapshot(tenantId, companyId, calculationId, agreementId, agreementRevision,
                sourceCloseId, periodStart, periodEnd, sourceCutoffAt, algorithmId, algorithmVersion,
                shariaPolicyId, shariaPolicyVersion, currencyCode, currencyScale, netResult, resultType,
                lossClassification, allocations, evidenceRefs, "0".repeat(64));
        return new CalculationSnapshot(tenantId, companyId, calculationId, agreementId, agreementRevision, sourceCloseId,
                periodStart, periodEnd, sourceCutoffAt, algorithmId, algorithmVersion, shariaPolicyId,
                shariaPolicyVersion, currencyCode, currencyScale, netResult, resultType, lossClassification,
                allocations, evidenceRefs, unhashed.computeContentHash());
    }

    private static void validateAllocation(ResultType type, LossClassification cause, BigDecimal net,
            List<AllocationLine> lines, int scale) {
        BigDecimal allocated = lines.stream().map(AllocationLine::amount).reduce(BigDecimal.ZERO.setScale(scale), BigDecimal::add);
        switch (type) {
            case PROFIT -> {
                if (cause != LossClassification.NONE || net.signum() <= 0 || allocated.compareTo(net) != 0)
                    throw new IllegalArgumentException("profit allocations must equal positive net result and have no loss classification");
            }
            case LOSS -> {
                if (!(cause == LossClassification.ORDINARY_BUSINESS || cause == LossClassification.FORCE_MAJEURE)
                        || net.signum() >= 0 || allocated.compareTo(net.abs()) != 0)
                    throw new IllegalArgumentException("automatic loss allocation requires eligible classification and exact total");
            }
            case BREAK_EVEN -> {
                if (cause != LossClassification.NONE || net.signum() != 0 || !lines.isEmpty())
                    throw new IllegalArgumentException("break-even snapshots require zero result and no allocations");
            }
            case RESPONSIBILITY_REVIEW_REQUIRED -> {
                if (cause == LossClassification.NONE || cause == LossClassification.ORDINARY_BUSINESS
                        || cause == LossClassification.FORCE_MAJEURE || net.signum() >= 0 || !lines.isEmpty())
                    throw new IllegalArgumentException("responsibility review snapshots cannot allocate loss automatically");
            }
            case POLICY_REVIEW_REQUIRED -> {
                if (!(cause == LossClassification.ORDINARY_BUSINESS || cause == LossClassification.FORCE_MAJEURE)
                        || net.signum() >= 0 || !lines.isEmpty())
                    throw new IllegalArgumentException("policy review snapshots cannot allocate loss automatically");
            }
        }
    }

    private static BigDecimal exactScale(BigDecimal value, int scale, String name) {
        Objects.requireNonNull(value, name);
        try { return value.setScale(scale, RoundingMode.UNNECESSARY); }
        catch (ArithmeticException ex) { throw new IllegalArgumentException(name + " exceeds currency scale", ex); }
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value;
    }
}

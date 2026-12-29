package tech.kayys.numou.syirkah.domain.calculation;

import tech.kayys.numou.syirkah.domain.agreement.AgreementPartyTerms;
import tech.kayys.numou.syirkah.domain.agreement.AgreementVersion;
import tech.kayys.numou.syirkah.domain.agreement.LossAllocationMode;
import tech.kayys.numou.syirkah.domain.agreement.SyirkahPartyRole;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Pure deterministic Syirkah calculation. It allocates economic results only;
 * it does not decide misconduct, recognize debt, post journals or transfer cash.
 */
public final class SyirkahCalculationEngine {
    public static final String ALGORITHM_ID = "numou-syirkah-calculation";
    public static final String ALGORITHM_VERSION = "1";

    public CalculationSnapshot calculate(
            String tenantId,
            String companyId,
            String calculationId,
            AgreementVersion agreement,
            String sourceCloseId,
            Instant sourceCutoffAt,
            FinancialResult financialResult,
            List<CapitalPosition> capitalPositions,
            LossClassification lossClassification,
            String shariaPolicyId,
            String shariaPolicyVersion) {

        Objects.requireNonNull(agreement, "agreement");
        Objects.requireNonNull(financialResult, "financialResult");
        Objects.requireNonNull(lossClassification, "lossClassification");
        Objects.requireNonNull(sourceCutoffAt, "sourceCutoffAt");
        if (!agreement.currencyCode().equals(financialResult.currencyCode()))
            throw new IllegalArgumentException("Agreement and financial result currencies differ");
        if (agreement.currencyScale() != financialResult.currencyScale())
            throw new IllegalArgumentException("Agreement and financial result precision policies differ");
        if (!agreement.isEffectiveOn(financialResult.periodStart()) || !agreement.isEffectiveOn(financialResult.periodEnd()))
            throw new IllegalArgumentException("One agreement revision must cover the entire calculation period");

        BigDecimal net = financialResult.netResult();
        List<CapitalPosition> positions = validateCapitalPositions(
                agreement, financialResult, capitalPositions, net.signum() < 0
                        && lossClassification.cause() != LossCause.NOT_APPLICABLE
                        && (lossClassification.cause() == LossCause.ORDINARY_BUSINESS
                            || lossClassification.cause() == LossCause.FORCE_MAJEURE)
                        && agreement.lossAllocationMode() != LossAllocationMode.MANUAL_REVIEW_REQUIRED);

        CalculationSnapshot.ResultType resultType;
        CalculationSnapshot.LossClassification snapshotCause = mapCause(lossClassification.cause());
        List<CalculationSnapshot.AllocationLine> allocations = List.of();

        if (net.signum() > 0) {
            requireNotLoss(lossClassification, "Profitable period");
            allocations = allocate(net, financialResult.currencyScale(),
                    agreement.parties().stream().map(p -> new Weight(p.partyId(),
                            BigInteger.valueOf(p.profitSharingRatio().basisPoints()),
                            "APPROVED_NISBAH", Integer.toString(p.profitSharingRatio().basisPoints()))).toList());
            resultType = CalculationSnapshot.ResultType.PROFIT;
            snapshotCause = CalculationSnapshot.LossClassification.NONE;
        } else if (net.signum() == 0) {
            requireNotLoss(lossClassification, "Break-even period");
            resultType = CalculationSnapshot.ResultType.BREAK_EVEN;
            snapshotCause = CalculationSnapshot.LossClassification.NONE;
        } else {
            if (lossClassification.cause() == LossCause.NOT_APPLICABLE)
                throw new IllegalArgumentException("A negative result requires an explicit loss classification");
            if (!isAutomaticallyAllocatable(lossClassification.cause())) {
                resultType = CalculationSnapshot.ResultType.RESPONSIBILITY_REVIEW_REQUIRED;
            } else if (agreement.lossAllocationMode() == LossAllocationMode.MANUAL_REVIEW_REQUIRED) {
                resultType = CalculationSnapshot.ResultType.POLICY_REVIEW_REQUIRED;
            } else {
                allocations = allocate(net.abs(), financialResult.currencyScale(), lossWeights(agreement, positions));
                resultType = CalculationSnapshot.ResultType.LOSS;
            }
        }

        List<String> evidence = new ArrayList<>(financialResult.evidenceRefs());
        evidence.addAll(lossClassification.evidenceRefs());
        positions.forEach(p -> evidence.add(p.evidenceRef()));
        evidence.add("calculation-input-sha256:" + inputHash(agreement, financialResult, positions, lossClassification));
        return CalculationSnapshot.create(
                tenantId, companyId, calculationId, agreement.agreementId(), agreement.revision(),
                sourceCloseId, financialResult.periodStart(), financialResult.periodEnd(), sourceCutoffAt,
                ALGORITHM_ID, ALGORITHM_VERSION, shariaPolicyId, shariaPolicyVersion,
                financialResult.currencyCode(), financialResult.currencyScale(), net,
                resultType, snapshotCause, allocations, evidence);
    }

    private static void requireNotLoss(LossClassification classification, String context) {
        if (classification.cause() != LossCause.NOT_APPLICABLE)
            throw new IllegalArgumentException(context + " must use NOT_APPLICABLE loss classification");
    }

    private static boolean isAutomaticallyAllocatable(LossCause cause) {
        return cause == LossCause.ORDINARY_BUSINESS || cause == LossCause.FORCE_MAJEURE;
    }

    private static CalculationSnapshot.LossClassification mapCause(LossCause cause) {
        return switch (cause) {
            case NOT_APPLICABLE -> CalculationSnapshot.LossClassification.NONE;
            case ORDINARY_BUSINESS -> CalculationSnapshot.LossClassification.ORDINARY_BUSINESS;
            case FORCE_MAJEURE -> CalculationSnapshot.LossClassification.FORCE_MAJEURE;
            case NEGLIGENCE, MISCONDUCT, CONTRACT_BREACH, UNDETERMINED -> CalculationSnapshot.LossClassification.DISPUTED;
        };
    }

    private static List<CapitalPosition> validateCapitalPositions(AgreementVersion agreement,
            FinancialResult result, List<CapitalPosition> supplied, boolean required) {
        List<CapitalPosition> positions = List.copyOf(Objects.requireNonNull(supplied, "capitalPositions"));
        if (!required && positions.isEmpty()) return List.of();
        Set<String> agreementParties = new HashSet<>();
        agreement.parties().forEach(p -> agreementParties.add(p.partyId()));
        Map<String, CapitalPosition> byParty = new HashMap<>();
        for (CapitalPosition position : positions) {
            if (!agreementParties.contains(position.partyId()))
                throw new IllegalArgumentException("Capital position belongs to a party outside the agreement: " + position.partyId());
            if (!result.currencyCode().equals(position.currencyCode()) || result.currencyScale() != position.currencyScale())
                throw new IllegalArgumentException("Capital position currency/precision mismatch: " + position.partyId());
            if (!result.periodEnd().equals(position.asOfDate()))
                throw new IllegalArgumentException("Capital position must be verified as of period end: " + position.partyId());
            if (byParty.put(position.partyId(), position) != null)
                throw new IllegalArgumentException("Duplicate capital position: " + position.partyId());
        }
        if (required && byParty.size() != agreement.parties().size())
            throw new IllegalArgumentException("A verified capital position is required for every agreement party");
        return positions.stream().sorted(Comparator.comparing(CapitalPosition::partyId)).toList();
    }

    private static List<Weight> lossWeights(AgreementVersion agreement, List<CapitalPosition> positions) {
        Map<String, CapitalPosition> byParty = new HashMap<>();
        positions.forEach(p -> byParty.put(p.partyId(), p));
        List<Weight> weights = new ArrayList<>();
        for (AgreementPartyTerms party : agreement.parties()) {
            if (agreement.lossAllocationMode() == LossAllocationMode.CAPITAL_PROVIDER_ONLY
                    && !party.role().contributesCapitalByRole()) continue;
            CapitalPosition position = byParty.get(party.partyId());
            if (position == null) throw new IllegalArgumentException("Missing capital position for " + party.partyId());
            BigInteger minorUnits = position.amountAtRisk().movePointRight(position.currencyScale()).toBigIntegerExact();
            if (minorUnits.signum() > 0) {
                String basis = agreement.lossAllocationMode() == LossAllocationMode.CAPITAL_PROVIDER_ONLY
                        ? "ELIGIBLE_CAPITAL_PROVIDER_AT_RISK" : "CAPITAL_AT_RISK";
                weights.add(new Weight(party.partyId(), minorUnits, basis, minorUnits.toString()));
            }
        }
        if (weights.isEmpty()) throw new IllegalStateException("No eligible positive capital-at-risk positions");
        return List.copyOf(weights);
    }

    /** Largest-remainder apportionment; ties are resolved by stable party ID. */
    private static List<CalculationSnapshot.AllocationLine> allocate(
            BigDecimal amount, int scale, List<Weight> weights) {
        BigInteger totalMinor = amount.movePointRight(scale).toBigIntegerExact();
        BigInteger totalWeight = weights.stream().map(Weight::value).reduce(BigInteger.ZERO, BigInteger::add);
        if (totalMinor.signum() < 0 || totalWeight.signum() <= 0)
            throw new IllegalArgumentException("Allocation amount and weights must be positive");
        List<Remainder> remainders = new ArrayList<>();
        BigInteger assigned = BigInteger.ZERO;
        for (Weight weight : weights) {
            BigInteger[] qr = totalMinor.multiply(weight.value()).divideAndRemainder(totalWeight);
            assigned = assigned.add(qr[0]);
            remainders.add(new Remainder(weight, qr[0], qr[1]));
        }
        int leftover = totalMinor.subtract(assigned).intValueExact();
        remainders.sort(Comparator.comparing(Remainder::remainder).reversed()
                .thenComparing(r -> r.weight().partyId()));
        Map<String, CalculationSnapshot.AllocationLine> result = new HashMap<>();
        for (int i = 0; i < remainders.size(); i++) {
            Remainder r = remainders.get(i);
            BigInteger minor = r.floor().add(i < leftover ? BigInteger.ONE : BigInteger.ZERO);
            if (minor.signum() > 0) {
                result.put(r.weight().partyId(), new CalculationSnapshot.AllocationLine(
                        r.weight().partyId(), new BigDecimal(minor, scale),
                        r.weight().basis(), r.weight().ratio()));
            }
        }
        return result.values().stream().sorted(Comparator.comparing(CalculationSnapshot.AllocationLine::partyId)).toList();
    }

    private static String inputHash(AgreementVersion agreement, FinancialResult result,
            List<CapitalPosition> positions, LossClassification loss) {
        StringBuilder canonical = new StringBuilder();
        append(canonical, "syirkah-calculation-input:v1");
        append(canonical, agreement.agreementId());
        append(canonical, Integer.toString(agreement.revision()));
        append(canonical, agreement.type().name());
        append(canonical, agreement.effectiveFrom().toString());
        append(canonical, agreement.effectiveUntil() == null ? "" : agreement.effectiveUntil().toString());
        append(canonical, agreement.currencyCode());
        append(canonical, Integer.toString(agreement.currencyScale()));
        append(canonical, agreement.lossAllocationMode().name());
        append(canonical, agreement.lossPolicyId());
        append(canonical, agreement.lossPolicyVersion());
        append(canonical, agreement.policyApprovalReference());
        append(canonical, agreement.agreementEvidenceId());
        append(canonical, agreement.approvedBy());
        append(canonical, agreement.approvedAt().toString());
        agreement.parties().stream().sorted(Comparator.comparing(AgreementPartyTerms::partyId)).forEach(p -> {
            append(canonical, p.partyId());
            append(canonical, p.role().name());
            append(canonical, Integer.toString(p.profitSharingRatio().basisPoints()));
        });
        append(canonical, result.periodStart().toString());
        append(canonical, result.periodEnd().toString());
        append(canonical, result.currencyCode());
        append(canonical, Integer.toString(result.currencyScale()));
        append(canonical, result.revenue().toPlainString());
        append(canonical, result.directCosts().toPlainString());
        append(canonical, result.operatingCosts().toPlainString());
        append(canonical, result.otherCosts().toPlainString());
        result.evidenceRefs().forEach(ref -> append(canonical, ref));
        append(canonical, loss.cause().name());
        loss.evidenceRefs().forEach(ref -> append(canonical, ref));
        append(canonical, loss.classifiedBy() == null ? "" : loss.classifiedBy());
        append(canonical, loss.classifiedAt() == null ? "" : loss.classifiedAt().toString());
        append(canonical, loss.decisionReference() == null ? "" : loss.decisionReference());
        positions.stream().sorted(Comparator.comparing(CapitalPosition::partyId)).forEach(p -> {
            append(canonical, p.partyId());
            append(canonical, p.amountAtRisk().toPlainString());
            append(canonical, p.currencyCode());
            append(canonical, Integer.toString(p.currencyScale()));
            append(canonical, p.asOfDate().toString());
            append(canonical, p.evidenceRef());
        });
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static void append(StringBuilder target, String value) {
        int bytes = value.getBytes(StandardCharsets.UTF_8).length;
        target.append(bytes).append(':').append(value);
    }

    private record Weight(String partyId, BigInteger value, String basis, String ratio) { }
    private record Remainder(Weight weight, BigInteger floor, BigInteger remainder) { }
}

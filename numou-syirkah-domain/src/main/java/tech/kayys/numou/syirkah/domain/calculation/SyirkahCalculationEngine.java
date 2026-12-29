package tech.kayys.numou.syirkah.domain.calculation;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import tech.kayys.numou.syirkah.domain.agreement.AgreementPartyTerms;
import tech.kayys.numou.syirkah.domain.agreement.AgreementVersion;
import tech.kayys.numou.syirkah.domain.agreement.LossAllocationMode;

/**
 * Pure deterministic economic calculation. It never posts journals, creates
 * partner debt, approves distributions, or executes payments.
 */
public final class SyirkahCalculationEngine {

    public CalculationSnapshot calculate(CalculationCommand command) {
        if (command == null) throw new NullPointerException("command");
        AgreementVersion agreement = command.agreement();
        validateAgreementWindow(agreement, command.periodStart(), command.periodEnd());
        if (!command.shariaPolicyId().equals(agreement.lossPolicyId())
                || !command.shariaPolicyVersion().equals(agreement.lossPolicyVersion())) {
            throw new IllegalArgumentException("Calculation policy must match the policy pinned to the agreement revision");
        }

        BigDecimal net = exactScale(command.netResult(), agreement.currencyScale(), "netResult");
        List<String> evidence = new ArrayList<>(command.evidenceRefs());
        List<CalculationSnapshot.AllocationLine> allocations = List.of();
        CalculationSnapshot.ResultType resultType;
        CalculationSnapshot.LossClassification cause = command.lossClassification();

        if (net.signum() > 0) {
            requireNoLossClassification(cause);
            List<Weight> weights = agreement.parties().stream()
                    .map(p -> new Weight(p.partyId(), BigInteger.valueOf(p.profitSharingRatio().basisPoints()), "NISBAH"))
                    .toList();
            allocations = allocate(net, agreement.currencyScale(), weights);
            resultType = CalculationSnapshot.ResultType.PROFIT;
        } else if (net.signum() == 0) {
            requireNoLossClassification(cause);
            resultType = CalculationSnapshot.ResultType.BREAK_EVEN;
        } else {
            if (cause == CalculationSnapshot.LossClassification.NONE) {
                throw new IllegalArgumentException("A negative result requires an evidence-backed loss classification");
            }
            if (cause != CalculationSnapshot.LossClassification.ORDINARY_BUSINESS
                    && cause != CalculationSnapshot.LossClassification.FORCE_MAJEURE) {
                resultType = CalculationSnapshot.ResultType.RESPONSIBILITY_REVIEW_REQUIRED;
            } else if (agreement.lossAllocationMode() == LossAllocationMode.MANUAL_REVIEW_REQUIRED) {
                resultType = CalculationSnapshot.ResultType.POLICY_REVIEW_REQUIRED;
            } else {
                List<CapitalPosition> positions = validateCapitalPositions(command.capitalPositions(), agreement,
                        command.periodEnd());
                positions.stream().map(CapitalPosition::evidenceRef).forEach(evidence::add);
                allocations = allocate(net.abs(), agreement.currencyScale(), lossWeights(agreement, positions));
                resultType = CalculationSnapshot.ResultType.LOSS;
            }
        }

        List<CalculationSnapshot.AllocationLine> lines = allocations;
        return CalculationSnapshot.create(
                command.tenantId(), command.companyId(), command.calculationId(),
                agreement.agreementId(), agreement.revision(), command.sourceCloseId(),
                command.periodStart(), command.periodEnd(), command.sourceCutoffAt(),
                command.algorithmId(), command.algorithmVersion(),
                command.shariaPolicyId(), command.shariaPolicyVersion(),
                agreement.currencyCode(), agreement.currencyScale(), net, resultType,
                cause, lines, evidence);
    }

    private static void validateAgreementWindow(AgreementVersion agreement, LocalDate start, LocalDate end) {
        if (!agreement.isEffectiveOn(start) || !agreement.isEffectiveOn(end)) {
            throw new IllegalArgumentException("One agreement revision must cover the entire calculation period; split periods across revisions");
        }
    }

    private static void requireNoLossClassification(CalculationSnapshot.LossClassification cause) {
        if (cause != CalculationSnapshot.LossClassification.NONE) {
            throw new IllegalArgumentException("Loss classification must be NONE for profit or break-even results");
        }
    }

    private static List<CapitalPosition> validateCapitalPositions(
            List<CapitalPosition> supplied, AgreementVersion agreement, LocalDate periodEnd) {
        Set<String> contractParties = new HashSet<>();
        agreement.parties().forEach(p -> contractParties.add(p.partyId()));
        Map<String, CapitalPosition> byParty = new HashMap<>();
        for (CapitalPosition position : supplied) {
            if (!contractParties.contains(position.partyId())) {
                throw new IllegalArgumentException("Capital position belongs to a non-agreement party: " + position.partyId());
            }
            if (!agreement.currencyCode().equals(position.currencyCode())
                    || agreement.currencyScale() != position.currencyScale()) {
                throw new IllegalArgumentException("Capital position currency or precision mismatch: " + position.partyId());
            }
            if (!periodEnd.equals(position.asOfDate())) {
                throw new IllegalArgumentException("Capital position must be as of period end: " + position.partyId());
            }
            if (byParty.put(position.partyId(), position) != null) {
                throw new IllegalArgumentException("Duplicate capital position: " + position.partyId());
            }
        }
        if (byParty.size() != contractParties.size()) {
            throw new IllegalArgumentException("A verified capital position is required for every agreement party before loss allocation");
        }
        return supplied.stream().sorted(Comparator.comparing(CapitalPosition::partyId)).toList();
    }

    private static List<Weight> lossWeights(AgreementVersion agreement, List<CapitalPosition> positions) {
        Map<String, CapitalPosition> byParty = new HashMap<>();
        positions.forEach(p -> byParty.put(p.partyId(), p));
        List<Weight> weights = new ArrayList<>();
        for (AgreementPartyTerms party : agreement.parties()) {
            if (agreement.lossAllocationMode() == LossAllocationMode.CAPITAL_PROVIDER_ONLY
                    && !party.role().contributesCapitalByRole()) continue;
            BigInteger amount = byParty.get(party.partyId()).amountAtRisk()
                    .movePointRight(agreement.currencyScale()).toBigIntegerExact();
            if (amount.signum() > 0) weights.add(new Weight(party.partyId(), amount, "CAPITAL_AT_RISK"));
        }
        if (weights.isEmpty()) throw new IllegalStateException("No eligible positive capital-at-risk position under the pinned loss policy");
        return List.copyOf(weights);
    }

    /** Largest-remainder apportionment in minor currency units with stable party-ID tie-breaks. */
    private static List<CalculationSnapshot.AllocationLine> allocate(
            BigDecimal amount, int scale, List<Weight> weights) {
        BigInteger totalMinor = amount.movePointRight(scale).toBigIntegerExact();
        BigInteger totalWeight = weights.stream().map(Weight::value).reduce(BigInteger.ZERO, BigInteger::add);
        if (totalWeight.signum() <= 0) throw new IllegalArgumentException("Allocation weights must have a positive total");

        List<Remainder> remainders = new ArrayList<>();
        BigInteger assigned = BigInteger.ZERO;
        for (Weight weight : weights) {
            BigInteger[] division = totalMinor.multiply(weight.value()).divideAndRemainder(totalWeight);
            assigned = assigned.add(division[0]);
            remainders.add(new Remainder(weight.partyId(), division[0], division[1], weight.basis()));
        }
        int remaining = totalMinor.subtract(assigned).intValueExact();
        remainders.sort(Comparator.comparing(Remainder::remainder).reversed()
                .thenComparing(Remainder::partyId));
        Map<String, BigInteger> result = new HashMap<>();
        for (int i = 0; i < remainders.size(); i++) {
            Remainder remainder = remainders.get(i);
            result.put(remainder.partyId(), remainder.floor().add(i < remaining ? BigInteger.ONE : BigInteger.ZERO));
        }
        Map<String, Weight> byParty = new HashMap<>();
        weights.forEach(w -> byParty.put(w.partyId(), w));
        return result.entrySet().stream().filter(e -> e.getValue().signum() > 0)
                .sorted(Map.Entry.comparingByKey())
                .map(e -> {
                    Weight weight = byParty.get(e.getKey());
                    BigDecimal allocated = new BigDecimal(e.getValue(), scale);
                    String ratio = new BigDecimal(weight.value()).divide(new BigDecimal(totalWeight), 12,
                            java.math.RoundingMode.HALF_EVEN).stripTrailingZeros().toPlainString();
                    return new CalculationSnapshot.AllocationLine(e.getKey(), allocated, weight.basis(), ratio);
                }).toList();
    }

    private static BigDecimal exactScale(BigDecimal value, int scale, String name) {
        try { return value.setScale(scale, java.math.RoundingMode.UNNECESSARY); }
        catch (ArithmeticException ex) { throw new IllegalArgumentException(name + " exceeds agreement currency scale", ex); }
    }

    private record Weight(String partyId, BigInteger value, String basis) { }
    private record Remainder(String partyId, BigInteger floor, BigInteger remainder, String basis) { }
}

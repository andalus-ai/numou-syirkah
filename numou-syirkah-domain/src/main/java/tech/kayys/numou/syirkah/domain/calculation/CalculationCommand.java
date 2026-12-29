package tech.kayys.numou.syirkah.domain.calculation;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

import tech.kayys.numou.syirkah.domain.agreement.AgreementVersion;

/** Complete, immutable input envelope for one deterministic close calculation. */
public record CalculationCommand(
        String tenantId,
        String companyId,
        String calculationId,
        AgreementVersion agreement,
        String sourceCloseId,
        LocalDate periodStart,
        LocalDate periodEnd,
        Instant sourceCutoffAt,
        String algorithmId,
        String algorithmVersion,
        String shariaPolicyId,
        String shariaPolicyVersion,
        BigDecimal netResult,
        List<String> evidenceRefs,
        CalculationSnapshot.LossClassification lossClassification,
        List<CapitalPosition> capitalPositions) {

    public CalculationCommand {
        tenantId = required(tenantId, "tenantId");
        companyId = required(companyId, "companyId");
        calculationId = required(calculationId, "calculationId");
        Objects.requireNonNull(agreement, "agreement");
        sourceCloseId = required(sourceCloseId, "sourceCloseId");
        Objects.requireNonNull(periodStart, "periodStart");
        Objects.requireNonNull(periodEnd, "periodEnd");
        if (periodEnd.isBefore(periodStart)) throw new IllegalArgumentException("periodEnd precedes periodStart");
        Objects.requireNonNull(sourceCutoffAt, "sourceCutoffAt");
        algorithmId = required(algorithmId, "algorithmId");
        algorithmVersion = required(algorithmVersion, "algorithmVersion");
        shariaPolicyId = required(shariaPolicyId, "shariaPolicyId");
        shariaPolicyVersion = required(shariaPolicyVersion, "shariaPolicyVersion");
        Objects.requireNonNull(netResult, "netResult");
        evidenceRefs = List.copyOf(Objects.requireNonNull(evidenceRefs, "evidenceRefs"));
        evidenceRefs = evidenceRefs.stream().map(ref -> required(ref, "evidenceRef")).distinct().sorted().toList();
        if (evidenceRefs.isEmpty()) throw new IllegalArgumentException("At least one reconciled close evidence reference is required");
        Objects.requireNonNull(lossClassification, "lossClassification");
        capitalPositions = List.copyOf(Objects.requireNonNull(capitalPositions, "capitalPositions"));
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.trim();
    }
}

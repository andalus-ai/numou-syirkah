package tech.kayys.numou.syirkah.domain.calculation;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CalculationSnapshotTest {
    private CalculationSnapshot profit() {
        return CalculationSnapshot.create("tenant-1", "company-1", "calc-1", "agreement-1", 2, "close-1",
                LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"),
                Instant.parse("2026-02-01T00:00:00Z"), "syirkah-profit", "1.0",
                "policy-default", "3", "IDR", 0, new BigDecimal("1000"),
                CalculationSnapshot.ResultType.PROFIT, CalculationSnapshot.LossClassification.NONE,
                List.of(new CalculationSnapshot.AllocationLine("party-b", new BigDecimal("400"), "nisbah", "0.4"),
                        new CalculationSnapshot.AllocationLine("party-a", new BigDecimal("600"), "nisbah", "0.6")),
                List.of("evidence-2", "evidence-1"));
    }

    @Test void canonicalHashIsStableAcrossInputOrdering() {
        var first = profit();
        var second = CalculationSnapshot.create("tenant-1", "company-1", "calc-1", "agreement-1", 2, "close-1",
                first.periodStart(), first.periodEnd(), first.sourceCutoffAt(), first.algorithmId(),
                first.algorithmVersion(), first.shariaPolicyId(), first.shariaPolicyVersion(),
                first.currencyCode(), first.currencyScale(), first.netResult(), first.resultType(),
                first.lossClassification(), List.of(
                        new CalculationSnapshot.AllocationLine("party-a", new BigDecimal("600"), "nisbah", "0.6"),
                        new CalculationSnapshot.AllocationLine("party-b", new BigDecimal("400"), "nisbah", "0.4")),
                List.of("evidence-1", "evidence-2"));
        assertEquals(first.contentHash(), second.contentHash());
        assertTrue(first.hasValidContentHash());
    }

    @Test void changingAnEconomicInputInvalidatesTheStoredHash() {
        var original = profit();
        var altered = new CalculationSnapshot(original.tenantId(), original.companyId(), original.calculationId(), original.agreementId(),
                original.agreementRevision(), original.sourceCloseId(), original.periodStart(),
                original.periodEnd(), original.sourceCutoffAt(), original.algorithmId(), "2.0",
                original.shariaPolicyId(), original.shariaPolicyVersion(), original.currencyCode(),
                original.currencyScale(), original.netResult(), original.resultType(),
                original.lossClassification(), original.allocations(), original.evidenceRefs(),
                original.contentHash());
        assertFalse(altered.hasValidContentHash());
    }

    @Test void allocationsMustEqualTheNetProfit() {
        assertThrows(IllegalArgumentException.class, () -> CalculationSnapshot.create("tenant-1", "company-1", "calc-2", "agreement-1", 1,
                "close-1", LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"),
                Instant.parse("2026-02-01T00:00:00Z"), "algo", "1", "policy", "1", "IDR", 0,
                new BigDecimal("1000"), CalculationSnapshot.ResultType.PROFIT, CalculationSnapshot.LossClassification.NONE,
                List.of(new CalculationSnapshot.AllocationLine("party-a", new BigDecimal("900"), "nisbah", "1")),
                List.of("evidence")));
    }

    @Test void reviewRequiredLossCannotHaveAutomaticAllocations() {
        assertThrows(IllegalArgumentException.class, () -> CalculationSnapshot.create("tenant-1", "company-1", "calc-3", "agreement-1", 1,
                "close-1", LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"),
                Instant.parse("2026-02-01T00:00:00Z"), "algo", "1", "policy", "1", "IDR", 0,
                new BigDecimal("-100"), CalculationSnapshot.ResultType.RESPONSIBILITY_REVIEW_REQUIRED,
                CalculationSnapshot.LossClassification.NEGLIGENCE,
                List.of(new CalculationSnapshot.AllocationLine("party-a", new BigDecimal("100"), "review", "1")),
                List.of("evidence")));
    }

    @Test void currencyScaleIsNeverSilentlyRounded() {
        assertThrows(IllegalArgumentException.class, () -> CalculationSnapshot.create("tenant-1", "company-1", "calc-4", "agreement-1", 1,
                "close-1", LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"),
                Instant.parse("2026-02-01T00:00:00Z"), "algo", "1", "policy", "1", "USD", 2,
                new BigDecimal("1.001"), CalculationSnapshot.ResultType.PROFIT, CalculationSnapshot.LossClassification.NONE,
                List.of(new CalculationSnapshot.AllocationLine("party-a", new BigDecimal("1.00"), "nisbah", "1")),
                List.of("evidence")));
    }
}

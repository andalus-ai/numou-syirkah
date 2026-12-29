package tech.kayys.numou.syirkah.application.calculation;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ApplyCalculationSnapshotTest {
    private CalculationSnapshot calculation() {
        return CalculationSnapshot.create("tenant-1", "company-1", "calc-1", "agreement-1", 1, "close-1",
                LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"),
                Instant.parse("2026-02-01T00:00:00Z"), "algorithm", "1", "policy", "v1",
                "IDR", 0, new BigDecimal("100"), CalculationSnapshot.ResultType.PROFIT,
                CalculationSnapshot.LossClassification.NONE,
                List.of(new CalculationSnapshot.AllocationLine("party-1", new BigDecimal("100"), "nisbah", "1")),
                List.of("evidence-1"));
    }

    private ApplyCalculationSnapshot.Approval approval(CalculationSnapshot snapshot) {
        return new ApplyCalculationSnapshot.Approval("approval-1",
                ApplyCalculationSnapshot.ApprovalState.APPROVED, "reviewer-1",
                Instant.parse("2026-02-02T00:00:00Z"), snapshot.contentHash(),
                snapshot.shariaPolicyId(), snapshot.shariaPolicyVersion());
    }

    @Test void approvedSnapshotWithMatchingHashAndPolicyCanBeWrapped() {
        var snapshot = calculation();
        assertDoesNotThrow(() -> new ApplyCalculationSnapshot("tenant-1", "company-1", "actor-1",
                snapshot, approval(snapshot), "idem-1", Instant.parse("2026-02-03T00:00:00Z"), "corr-1", "cause-1"));
    }

    @Test void tenantAndCompanyScopeMustMatchTheCalculation() {
        var snapshot = calculation();
        assertThrows(IllegalArgumentException.class, () -> new ApplyCalculationSnapshot("tenant-2", "company-1",
                "actor-1", snapshot, approval(snapshot), "idem-1",
                Instant.parse("2026-02-03T00:00:00Z"), "corr-1", "cause-1"));
        assertThrows(IllegalArgumentException.class, () -> new ApplyCalculationSnapshot("tenant-1", "company-2",
                "actor-1", snapshot, approval(snapshot), "idem-2",
                Instant.parse("2026-02-03T00:00:00Z"), "corr-1", "cause-1"));
    }

    @Test void approvalMustBindToExactCalculationHash() {
        var snapshot = calculation();
        var mismatched = new ApplyCalculationSnapshot.Approval("approval-1",
                ApplyCalculationSnapshot.ApprovalState.APPROVED, "reviewer-1",
                Instant.parse("2026-02-02T00:00:00Z"), "0".repeat(64),
                snapshot.shariaPolicyId(), snapshot.shariaPolicyVersion());
        assertThrows(IllegalArgumentException.class, () -> new ApplyCalculationSnapshot("tenant-1", "company-1",
                "actor-1", snapshot, mismatched, "idem-1", Instant.now(), "corr-1", "cause-1"));
    }

    @Test void reviewRequiredApprovalCannotBeApplied() {
        var snapshot = calculation();
        var review = new ApplyCalculationSnapshot.Approval("approval-1",
                ApplyCalculationSnapshot.ApprovalState.REVIEW_REQUIRED, "reviewer-1",
                Instant.now(), snapshot.contentHash(), snapshot.shariaPolicyId(), snapshot.shariaPolicyVersion());
        assertThrows(IllegalArgumentException.class, () -> new ApplyCalculationSnapshot("tenant-1", "company-1",
                "actor-1", snapshot, review, "idem-1", Instant.now(), "corr-1", "cause-1"));
    }
}

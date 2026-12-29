package tech.kayys.numou.syirkah.domain.calculation;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.syirkah.domain.agreement.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SyirkahCalculationEngineTest {
    private static final LocalDate START = LocalDate.parse("2026-01-01");
    private static final LocalDate END = LocalDate.parse("2026-01-31");
    private static final Instant CUTOFF = Instant.parse("2026-02-01T00:00:00Z");
    private final SyirkahCalculationEngine engine = new SyirkahCalculationEngine();

    private static AgreementVersion mudharabah() {
        return agreement(SyirkahType.MUDHARABAH, LossAllocationMode.CAPITAL_PROVIDER_ONLY,
                SyirkahPartyRole.CAPITAL_PROVIDER, SyirkahPartyRole.MANAGING_PARTNER);
    }

    private static AgreementVersion musyarakah() {
        return agreement(SyirkahType.MUSYARAKAH, LossAllocationMode.CAPITAL_PROPORTION,
                SyirkahPartyRole.CAPITAL_AND_MANAGING_PARTNER, SyirkahPartyRole.CAPITAL_AND_MANAGING_PARTNER);
    }

    private static AgreementVersion agreement(SyirkahType type, LossAllocationMode mode,
            SyirkahPartyRole roleA, SyirkahPartyRole roleB) {
        return new AgreementVersion("agreement-1", 1, type, START, null, "IDR", 0,
                mode, "loss-policy", "v1", "policy-approval-1", "signed-akad-1",
                "approver-1", Instant.parse("2025-12-31T10:00:00Z"),
                List.of(
                        new AgreementPartyTerms("party-a", roleA,
                                ProfitSharingRatio.ofPercent(new BigDecimal("60"))),
                        new AgreementPartyTerms("party-b", roleB,
                                ProfitSharingRatio.ofPercent(new BigDecimal("40")))));
    }

    private static FinancialResult result(String revenue, String direct, String operating, String other) {
        return new FinancialResult(START, END, "IDR", 0, new BigDecimal(revenue),
                new BigDecimal(direct), new BigDecimal(operating), new BigDecimal(other),
                List.of("finance-close-evidence-1"));
    }

    private static CapitalPosition capital(String party, String amount) {
        return new CapitalPosition(party, new BigDecimal(amount), "IDR", 0, END,
                "capital-evidence-" + party);
    }

    private CalculationSnapshot calculate(AgreementVersion agreement, FinancialResult result,
            List<CapitalPosition> positions, LossClassification classification, String id) {
        return engine.calculate("tenant-1", "company-1", id, agreement, "close-1", CUTOFF,
                result, positions, classification, "sharia-profile", "2026.1");
    }

    private static BigDecimal allocation(CalculationSnapshot snapshot, String party) {
        return snapshot.allocations().stream().filter(line -> line.partyId().equals(party))
                .map(CalculationSnapshot.AllocationLine::amount).findFirst().orElse(BigDecimal.ZERO);
    }

    private static BigDecimal total(CalculationSnapshot snapshot) {
        return snapshot.allocations().stream().map(CalculationSnapshot.AllocationLine::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test void allocatesProfitByApprovedNisbahAndPreservesEveryMinorUnit() {
        CalculationSnapshot snapshot = calculate(mudharabah(), result("10101", "0", "0", "0"),
                List.of(), LossClassification.notApplicable(), "profit-1");
        assertEquals(CalculationSnapshot.ResultType.PROFIT, snapshot.resultType());
        assertEquals(new BigDecimal("6061"), allocation(snapshot, "party-a"));
        assertEquals(new BigDecimal("4040"), allocation(snapshot, "party-b"));
        assertEquals(new BigDecimal("10101"), total(snapshot));
        assertTrue(snapshot.hasValidContentHash());
        assertTrue(snapshot.evidenceRefs().stream().anyMatch(e -> e.startsWith("calculation-input-sha256:")));
    }

    @Test void largestRemainderTiesAreResolvedByStablePartyId() {
        AgreementVersion equal = new AgreementVersion("agreement-2", 1, SyirkahType.MUDHARABAH,
                START, null, "IDR", 0, LossAllocationMode.CAPITAL_PROVIDER_ONLY,
                "loss-policy", "v1", "approval", "akad", "approver", CUTOFF,
                List.of(
                        new AgreementPartyTerms("party-b", SyirkahPartyRole.MANAGING_PARTNER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("50"))),
                        new AgreementPartyTerms("party-a", SyirkahPartyRole.CAPITAL_PROVIDER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("50")))));
        CalculationSnapshot snapshot = calculate(equal, result("1", "0", "0", "0"),
                List.of(), LossClassification.notApplicable(), "tie-1");
        assertEquals(new BigDecimal("1"), allocation(snapshot, "party-a"));
        assertEquals(BigDecimal.ZERO, allocation(snapshot, "party-b"));
        assertEquals(new BigDecimal("1"), total(snapshot));
    }

    @Test void ordinaryMudharabahLossUsesVerifiedCapitalProviderPositionOnly() {
        CalculationSnapshot snapshot = calculate(mudharabah(), result("0", "101", "0", "0"),
                List.of(capital("party-a", "1000"), capital("party-b", "0")),
                LossClassification.reviewed(LossCause.ORDINARY_BUSINESS, List.of("loss-evidence"),
                        "reviewer", CUTOFF, "decision-1"), "loss-1");
        assertEquals(CalculationSnapshot.ResultType.LOSS, snapshot.resultType());
        assertEquals(new BigDecimal("101"), allocation(snapshot, "party-a"));
        assertEquals(BigDecimal.ZERO, allocation(snapshot, "party-b"));
        assertEquals(new BigDecimal("101"), total(snapshot));
        assertTrue(snapshot.evidenceRefs().contains("capital-evidence-party-a"));
        assertTrue(snapshot.evidenceRefs().contains("capital-evidence-party-b"));
    }

    @Test void musyarakahLossUsesVerifiedCapitalAtRiskAndExactApportionment() {
        CalculationSnapshot snapshot = calculate(musyarakah(), result("0", "10001", "0", "0"),
                List.of(capital("party-a", "2000"), capital("party-b", "1000")),
                LossClassification.reviewed(LossCause.ORDINARY_BUSINESS, List.of("loss-evidence"),
                        "reviewer", CUTOFF, "decision-2"), "loss-2");
        assertEquals(CalculationSnapshot.ResultType.LOSS, snapshot.resultType());
        assertEquals(new BigDecimal("6667"), allocation(snapshot, "party-a"));
        assertEquals(new BigDecimal("3334"), allocation(snapshot, "party-b"));
        assertEquals(new BigDecimal("10001"), total(snapshot));
    }

    @Test void allegedMisconductNeverAutomaticallyCreatesPartnerDebtOrAllocation() {
        CalculationSnapshot snapshot = calculate(mudharabah(), result("0", "250", "0", "0"),
                List.of(), LossClassification.reviewed(LossCause.MISCONDUCT, List.of("investigation-1"),
                        "reviewer", CUTOFF, "decision-3"), "review-1");
        assertEquals(CalculationSnapshot.ResultType.RESPONSIBILITY_REVIEW_REQUIRED, snapshot.resultType());
        assertEquals(CalculationSnapshot.LossClassification.DISPUTED, snapshot.lossClassification());
        assertTrue(snapshot.allocations().isEmpty());
        assertEquals(new BigDecimal("-250"), snapshot.netResult());
    }

    @Test void manualPolicyRequiresReviewRatherThanAutomaticLossAllocation() {
        AgreementVersion manual = agreement(SyirkahType.MUSYARAKAH, LossAllocationMode.MANUAL_REVIEW_REQUIRED,
                SyirkahPartyRole.CAPITAL_AND_MANAGING_PARTNER, SyirkahPartyRole.CAPITAL_AND_MANAGING_PARTNER);
        CalculationSnapshot snapshot = calculate(manual, result("0", "50", "0", "0"),
                List.of(), LossClassification.reviewed(LossCause.FORCE_MAJEURE, List.of("force-majeure"),
                        "reviewer", CUTOFF, "decision-4"), "review-2");
        assertEquals(CalculationSnapshot.ResultType.POLICY_REVIEW_REQUIRED, snapshot.resultType());
        assertTrue(snapshot.allocations().isEmpty());
    }

    @Test void rejectsCapitalPositionWithWrongPeriodOrUnknownParty() {
        assertThrows(IllegalArgumentException.class, () -> calculate(mudharabah(), result("0", "10", "0", "0"),
                List.of(new CapitalPosition("party-a", new BigDecimal("100"), "IDR", 0,
                                END.minusDays(1), "capital-a"), capital("party-b", "0")),
                LossClassification.reviewed(LossCause.ORDINARY_BUSINESS, List.of("loss"),
                        "reviewer", CUTOFF, "decision"), "bad-date"));
        assertThrows(IllegalArgumentException.class, () -> calculate(mudharabah(), result("0", "10", "0", "0"),
                List.of(capital("party-a", "100"), capital("outsider", "0")),
                LossClassification.reviewed(LossCause.ORDINARY_BUSINESS, List.of("loss"),
                        "reviewer", CUTOFF, "decision"), "unknown-party"));
    }

    @Test void rejectsAgreementRevisionThatDoesNotCoverEntireClosePeriod() {
        AgreementVersion midPeriod = new AgreementVersion("agreement-3", 2,
                SyirkahType.MUDHARABAH, END, null, "IDR", 0,
                LossAllocationMode.CAPITAL_PROVIDER_ONLY, "loss-policy", "v2",
                "approval-2", "akad-2", "approver", CUTOFF,
                mudharabah().parties());
        assertThrows(IllegalArgumentException.class, () -> calculate(midPeriod,
                result("100", "0", "0", "0"), List.of(),
                LossClassification.notApplicable(), "wrong-revision"));
    }

    @Test void inputEvidenceAndCapitalChangesProduceDifferentSnapshotHashes() {
        CalculationSnapshot first = calculate(musyarakah(), result("0", "100", "0", "0"),
                List.of(capital("party-a", "200"), capital("party-b", "100")),
                LossClassification.reviewed(LossCause.ORDINARY_BUSINESS, List.of("loss"),
                        "reviewer", CUTOFF, "decision"), "hash-1");
        CalculationSnapshot second = calculate(musyarakah(), result("0", "100", "0", "0"),
                List.of(capital("party-a", "201"), capital("party-b", "100")),
                LossClassification.reviewed(LossCause.ORDINARY_BUSINESS, List.of("loss"),
                        "reviewer", CUTOFF, "decision"), "hash-2");
        assertNotEquals(first.contentHash(), second.contentHash());
        assertTrue(first.hasValidContentHash());
        assertTrue(second.hasValidContentHash());
    }
}

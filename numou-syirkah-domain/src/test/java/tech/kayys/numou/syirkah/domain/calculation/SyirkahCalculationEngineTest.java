package tech.kayys.numou.syirkah.domain.calculation;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import tech.kayys.numou.syirkah.domain.agreement.AgreementPartyTerms;
import tech.kayys.numou.syirkah.domain.agreement.AgreementVersion;
import tech.kayys.numou.syirkah.domain.agreement.LossAllocationMode;
import tech.kayys.numou.syirkah.domain.agreement.ProfitSharingRatio;
import tech.kayys.numou.syirkah.domain.agreement.SyirkahPartyRole;
import tech.kayys.numou.syirkah.domain.agreement.SyirkahType;

import static org.junit.jupiter.api.Assertions.*;

class SyirkahCalculationEngineTest {
    private static final LocalDate START = LocalDate.parse("2026-01-01");
    private static final LocalDate END = LocalDate.parse("2026-01-31");
    private final SyirkahCalculationEngine engine = new SyirkahCalculationEngine();

    @Test void allocatesProfitByNisbahAndPreservesTheExactTotal() {
        var snapshot = calculate(agreement(), new BigDecimal("101.00"),
                CalculationSnapshot.LossClassification.NONE, List.of());
        assertEquals(CalculationSnapshot.ResultType.PROFIT, snapshot.resultType());
        assertEquals(new BigDecimal("60.60"), allocation(snapshot, "capital"));
        assertEquals(new BigDecimal("40.40"), allocation(snapshot, "manager"));
        assertEquals(new BigDecimal("101.00"), allocated(snapshot));
        assertTrue(snapshot.hasValidContentHash());
    }

    @Test void ordinaryMudharabahLossUsesVerifiedCapitalProviderPositionOnly() {
        var positions = List.of(position("capital", "1000.00"), position("manager", "0.00"));
        var snapshot = calculate(agreement(), new BigDecimal("-101.00"),
                CalculationSnapshot.LossClassification.ORDINARY_BUSINESS, positions);
        assertEquals(CalculationSnapshot.ResultType.LOSS, snapshot.resultType());
        assertEquals(new BigDecimal("101.00"), allocation(snapshot, "capital"));
        assertEquals(new BigDecimal("101.00"), allocated(snapshot));
        assertTrue(snapshot.evidenceRefs().contains("capital-evidence-capital"));
    }

    @Test void misconductNeverAutomaticallyCreatesPartnerDebtOrLossAllocation() {
        var snapshot = calculate(agreement(), new BigDecimal("-25.00"),
                CalculationSnapshot.LossClassification.DISPUTED,
                List.of(position("capital", "1000.00"), position("manager", "0.00")));
        assertEquals(CalculationSnapshot.ResultType.RESPONSIBILITY_REVIEW_REQUIRED, snapshot.resultType());
        assertTrue(snapshot.allocations().isEmpty());
    }

    @Test void largestRemainderUsesStablePartyIdTieBreak() {
        var equal = new AgreementVersion("agreement-2", 1, SyirkahType.MUSYARAKAH, START, END,
                "USD", 2, LossAllocationMode.CAPITAL_PROPORTION, "loss-policy", "v1",
                "approval", "signed", "approver", Instant.parse("2025-12-31T10:00:00Z"),
                List.of(
                        new AgreementPartyTerms("party-b", SyirkahPartyRole.CAPITAL_AND_MANAGING_PARTNER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("50"))),
                        new AgreementPartyTerms("party-a", SyirkahPartyRole.CAPITAL_AND_MANAGING_PARTNER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("50")))));
        var snapshot = calculate(equal, new BigDecimal("0.01"),
                CalculationSnapshot.LossClassification.NONE, List.of());
        assertEquals(new BigDecimal("0.01"), allocation(snapshot, "party-a"));
        assertEquals(new BigDecimal("0.00"), snapshot.allocations().stream()
                .filter(line -> line.partyId().equals("party-b")).map(CalculationSnapshot.AllocationLine::amount)
                .findFirst().orElse(BigDecimal.ZERO.setScale(2)));
    }

    @Test void requiresOneAgreementRevisionToCoverWholePeriod() {
        var shortAgreement = new AgreementVersion("agreement-3", 1, SyirkahType.MUDHARABAH,
                START, LocalDate.parse("2026-01-15"), "USD", 2,
                LossAllocationMode.CAPITAL_PROVIDER_ONLY, "loss-policy", "v1",
                "approval", "signed", "approver", Instant.parse("2025-12-31T10:00:00Z"),
                List.of(
                        new AgreementPartyTerms("capital", SyirkahPartyRole.CAPITAL_PROVIDER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("60"))),
                        new AgreementPartyTerms("manager", SyirkahPartyRole.MANAGING_PARTNER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("40")))));
        assertThrows(IllegalArgumentException.class, () -> calculate(shortAgreement,
                new BigDecimal("10.00"), CalculationSnapshot.LossClassification.NONE, List.of()));
    }

    @Test void rejectsCapitalPositionsFromAnotherCurrencyOrCloseDate() {
        var wrongDate = new CapitalPosition("capital", new BigDecimal("10.00"), "USD", 2,
                END.minusDays(1), "capital-evidence");
        assertThrows(IllegalArgumentException.class, () -> calculate(agreement(),
                new BigDecimal("-1.00"), CalculationSnapshot.LossClassification.ORDINARY_BUSINESS,
                List.of(wrongDate, position("manager", "0.00"))));
    }

    private CalculationSnapshot calculate(AgreementVersion agreement, BigDecimal net,
            CalculationSnapshot.LossClassification classification, List<CapitalPosition> positions) {
        int scale = agreement.currencyScale();
        BigDecimal zero = BigDecimal.ZERO.setScale(scale);
        FinancialResult financial = new FinancialResult(START, END, agreement.currencyCode(), scale,
                net.signum() > 0 ? net : zero, net.signum() < 0 ? net.abs() : zero,
                zero, zero, List.of("reconciled-close-evidence"));
        LossCause cause = switch (classification) {
            case NONE -> LossCause.NOT_APPLICABLE;
            case ORDINARY_BUSINESS -> LossCause.ORDINARY_BUSINESS;
            case FORCE_MAJEURE -> LossCause.FORCE_MAJEURE;
            case NEGLIGENCE, MISCONDUCT, DISPUTED -> LossCause.MISCONDUCT;
        };
        LossClassification loss = cause == LossCause.NOT_APPLICABLE
                ? LossClassification.notApplicable()
                : LossClassification.reviewed(cause, List.of("loss-review-evidence"), "reviewer",
                        Instant.parse("2026-02-01T00:00:00Z"), "loss-review-decision");
        return engine.calculate("tenant-1", "company-1", "calc-1", agreement, "close-1",
                Instant.parse("2026-02-01T00:00:00Z"), financial, positions, loss,
                agreement.lossPolicyId(), agreement.lossPolicyVersion());
    }

    private static AgreementVersion agreement() {
        return new AgreementVersion("agreement-1", 1, SyirkahType.MUDHARABAH, START, END,
                "USD", 2, LossAllocationMode.CAPITAL_PROVIDER_ONLY, "loss-policy", "v1",
                "policy-approval", "signed-akad", "approver", Instant.parse("2025-12-31T10:00:00Z"),
                List.of(
                        new AgreementPartyTerms("capital", SyirkahPartyRole.CAPITAL_PROVIDER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("60"))),
                        new AgreementPartyTerms("manager", SyirkahPartyRole.MANAGING_PARTNER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("40")))));
    }

    private static CapitalPosition position(String party, String amount) {
        return new CapitalPosition(party, new BigDecimal(amount), "USD", 2, END, "capital-evidence-" + party);
    }

    private static BigDecimal allocation(CalculationSnapshot snapshot, String party) {
        return snapshot.allocations().stream().filter(a -> a.partyId().equals(party))
                .map(CalculationSnapshot.AllocationLine::amount).findFirst().orElse(BigDecimal.ZERO.setScale(2));
    }

    private static BigDecimal allocated(CalculationSnapshot snapshot) {
        return snapshot.allocations().stream().map(CalculationSnapshot.AllocationLine::amount)
                .reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
    }
}

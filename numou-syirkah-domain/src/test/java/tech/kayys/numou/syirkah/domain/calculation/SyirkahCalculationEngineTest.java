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
        var snapshot = engine.calculate(command(agreement(), new BigDecimal("101.00"),
                CalculationSnapshot.LossClassification.NONE, List.of()));
        assertEquals(CalculationSnapshot.ResultType.PROFIT, snapshot.resultType());
        assertEquals(new BigDecimal("60.60"), allocation(snapshot, "capital"));
        assertEquals(new BigDecimal("40.40"), allocation(snapshot, "manager"));
        assertEquals(new BigDecimal("101.00"), allocated(snapshot));
        assertTrue(snapshot.hasValidContentHash());
    }

    @Test void ordinaryMudharabahLossUsesVerifiedCapitalProviderPositionOnly() {
        var positions = List.of(position("capital", "1000.00"), position("manager", "0.00"));
        var snapshot = engine.calculate(command(agreement(), new BigDecimal("-101.00"),
                CalculationSnapshot.LossClassification.ORDINARY_BUSINESS, positions));
        assertEquals(CalculationSnapshot.ResultType.LOSS, snapshot.resultType());
        assertEquals(new BigDecimal("101.00"), allocation(snapshot, "capital"));
        assertEquals(new BigDecimal("101.00"), allocated(snapshot));
        assertTrue(snapshot.evidenceRefs().contains("capital-evidence-capital"));
    }

    @Test void misconductNeverAutomaticallyCreatesPartnerDebtOrLossAllocation() {
        var snapshot = engine.calculate(command(agreement(), new BigDecimal("-25.00"),
                CalculationSnapshot.LossClassification.MISCONDUCT,
                List.of(position("capital", "1000.00"), position("manager", "0.00"))));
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
        var snapshot = engine.calculate(command(equal, new BigDecimal("0.01"),
                CalculationSnapshot.LossClassification.NONE, List.of()));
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
        assertThrows(IllegalArgumentException.class, () -> engine.calculate(command(shortAgreement,
                new BigDecimal("10.00"), CalculationSnapshot.LossClassification.NONE, List.of())));
    }

    @Test void rejectsCapitalPositionsFromAnotherCurrencyOrCloseDate() {
        var wrongDate = new CapitalPosition("capital", new BigDecimal("10.00"), "USD", 2,
                END.minusDays(1), "capital-evidence");
        assertThrows(IllegalArgumentException.class, () -> engine.calculate(command(agreement(),
                new BigDecimal("-1.00"), CalculationSnapshot.LossClassification.ORDINARY_BUSINESS,
                List.of(wrongDate, position("manager", "0.00")))));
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

    private static CalculationCommand command(AgreementVersion agreement, BigDecimal net,
            CalculationSnapshot.LossClassification cause, List<CapitalPosition> positions) {
        return new CalculationCommand("tenant-1", "company-1", "calc-1", agreement, "close-1",
                START, END, Instant.parse("2026-02-01T00:00:00Z"), "syirkah-allocation", "1.0",
                agreement.lossPolicyId(), agreement.lossPolicyVersion(), net,
                List.of("reconciled-close-evidence"), cause, positions);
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

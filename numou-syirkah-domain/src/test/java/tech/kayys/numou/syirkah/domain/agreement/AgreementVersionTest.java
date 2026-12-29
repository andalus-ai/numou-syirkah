package tech.kayys.numou.syirkah.domain.agreement;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AgreementVersionTest {
    private static final LocalDate START = LocalDate.parse("2026-01-01");

    private AgreementVersion mudharabah() {
        return new AgreementVersion("agreement-1", 1, SyirkahType.MUDHARABAH,
                START, null, "IDR", 0, LossAllocationMode.CAPITAL_PROVIDER_ONLY,
                "mudharabah-loss", "v1", "policy-approval-1", "signed-akad-1",
                "approver-1", Instant.parse("2025-12-31T10:00:00Z"),
                List.of(
                        new AgreementPartyTerms("capital", SyirkahPartyRole.CAPITAL_PROVIDER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("60"))),
                        new AgreementPartyTerms("manager", SyirkahPartyRole.MANAGING_PARTNER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("40")))));
    }

    @Test void preservesImmutableRevisionTermsAndEffectiveWindow() {
        AgreementVersion agreement = mudharabah();
        assertEquals(1, agreement.revision());
        assertEquals("IDR", agreement.currencyCode());
        assertTrue(agreement.isEffectiveOn(START));
        assertTrue(agreement.isEffectiveOn(LocalDate.parse("2030-01-01")));
        assertEquals(6_000, agreement.party("capital").profitSharingRatio().basisPoints());
        assertThrows(UnsupportedOperationException.class, () -> agreement.parties().clear());
    }

    @Test void nisbahMustTotalExactlyOneHundredPercent() {
        assertThrows(IllegalArgumentException.class, () -> new AgreementVersion(
                "agreement-1", 1, SyirkahType.MUDHARABAH, START, null,
                "IDR", 0, LossAllocationMode.CAPITAL_PROVIDER_ONLY,
                "policy", "v1", "approval", "evidence", "approver",
                Instant.parse("2025-12-31T10:00:00Z"),
                List.of(
                        new AgreementPartyTerms("capital", SyirkahPartyRole.CAPITAL_PROVIDER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("60"))),
                        new AgreementPartyTerms("manager", SyirkahPartyRole.MANAGING_PARTNER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("39"))))));
    }

    @Test void mudharabahRequiresCapitalProviderAndManager() {
        assertThrows(IllegalArgumentException.class, () -> new AgreementVersion(
                "agreement-1", 1, SyirkahType.MUDHARABAH, START, null,
                "IDR", 0, LossAllocationMode.CAPITAL_PROVIDER_ONLY,
                "policy", "v1", "approval", "evidence", "approver",
                Instant.parse("2025-12-31T10:00:00Z"),
                List.of(
                        new AgreementPartyTerms("capital-a", SyirkahPartyRole.CAPITAL_PROVIDER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("60"))),
                        new AgreementPartyTerms("capital-b", SyirkahPartyRole.CAPITAL_PROVIDER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("40"))))));
    }

    @Test void unsupportedAutomaticLossPolicyIsRejectedForStructure() {
        assertThrows(IllegalArgumentException.class, () -> new AgreementVersion(
                "agreement-1", 1, SyirkahType.ABDAN, START, null,
                "IDR", 0, LossAllocationMode.CAPITAL_PROPORTION,
                "policy", "v1", "approval", "evidence", "approver",
                Instant.parse("2025-12-31T10:00:00Z"),
                List.of(
                        new AgreementPartyTerms("a", SyirkahPartyRole.WORKING_PARTNER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("50"))),
                        new AgreementPartyTerms("b", SyirkahPartyRole.WORKING_PARTNER,
                                ProfitSharingRatio.ofPercent(new BigDecimal("50"))))));
    }

    @Test void ratioRejectsPrecisionThatCannotBeRepresentedInBasisPoints() {
        assertThrows(IllegalArgumentException.class,
                () -> ProfitSharingRatio.ofPercent(new BigDecimal("12.345")));
    }
}

package tech.kayys.numou.syirkah.application.finance;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FinancePostingPortTest {

    @Test
    void postingIntentCopiesFactsAndPreservesEconomicProvenance() {
        var facts = new ArrayList<FinancePostingPort.EconomicFact>();
        facts.add(new FinancePostingPort.EconomicFact(
                "fact-1", "party-1", FinancePostingPort.FactKind.PROFIT_ENTITLEMENT,
                new BigDecimal("125.00"), "movement-1"));

        var intent = new FinancePostingPort.PostingIntent(
                "tenant-1", "company-1", "syirkah:agreement-1:close-1",
                "event-1", "agreement-1", 4, "close-1", "calculation-1",
                "a".repeat(64), 12, "IDR", 0, facts,
                Instant.parse("2026-12-29T00:00:00Z"), "correlation-1", "causation-1");

        facts.clear();

        assertEquals(1, intent.facts().size());
        assertEquals("movement-1", intent.facts().getFirst().sourceMovementId());
        assertThrows(UnsupportedOperationException.class, () -> intent.facts().clear());
    }

    @Test
    void rejectsInvalidCalculationHashAndNonPositiveEconomicFact() {
        assertThrows(IllegalArgumentException.class, () -> new FinancePostingPort.PostingIntent(
                "tenant-1", "company-1", "idem-1", "event-1", "agreement-1", 1,
                "close-1", "calculation-1", "not-a-hash", 1, "IDR", 0,
                List.of(new FinancePostingPort.EconomicFact(
                        "fact-1", "party-1", FinancePostingPort.FactKind.PROFIT_ENTITLEMENT,
                        BigDecimal.ONE, "movement-1")),
                Instant.now(), null, null));

        assertThrows(IllegalArgumentException.class, () -> new FinancePostingPort.EconomicFact(
                "fact-1", "party-1", FinancePostingPort.FactKind.PROFIT_ENTITLEMENT,
                BigDecimal.ZERO, "movement-1"));
    }

    @Test
    void rejectedPostingReceiptRequiresCanonicalReasonCode() {
        assertThrows(IllegalArgumentException.class,
                () -> new FinancePostingPort.PostingReceipt(null,
                        FinancePostingPort.PostingStatus.REJECTED, null, " "));
    }
}

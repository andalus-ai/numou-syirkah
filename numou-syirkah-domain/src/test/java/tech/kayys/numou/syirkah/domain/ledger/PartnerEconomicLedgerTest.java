package tech.kayys.numou.syirkah.domain.ledger;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PartnerEconomicLedgerTest {
    private static final Instant NOW = Instant.parse("2026-02-01T00:00:00Z");

    @Test void appendsOrderedImmutableEconomicMovementsAndComputesCapital() {
        var ledger = new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0);
        ledger.append(movement("m1", "partner-1", PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, "100000", 1));
        ledger.append(movement("m2", "partner-1", PartnerEconomicMovement.MovementType.CAPITAL_RETURN, "25000", 2));
        assertEquals(new BigDecimal("75000"), ledger.capitalBalance("partner-1"));
        assertEquals(2, ledger.lastSequence());
        assertEquals(2, ledger.movements().size());
        assertThrows(UnsupportedOperationException.class, () -> ledger.movements().clear());
    }

    @Test void preventsSequenceGapsAndDuplicateMovementIds() {
        var ledger = new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0);
        assertThrows(IllegalArgumentException.class, () -> ledger.append(movement("m1", "p1",
                PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, "1", 2)));
        ledger.append(movement("m1", "p1", PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, "1", 1));
        assertThrows(IllegalArgumentException.class, () -> ledger.append(movement("m1", "p1",
                PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, "1", 2)));
    }

    @Test void rejectsCrossTenantAndCurrencyMovement() {
        var ledger = new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0);
        var foreign = new PartnerEconomicMovement("m1", "t2", "c1", "a1", 1, "p1",
                PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, new BigDecimal("1"),
                "IDR", 0, "source", hash(), "evidence", 1, NOW);
        assertThrows(IllegalArgumentException.class, () -> ledger.append(foreign));
    }

    @Test void distinguishesProfitEntitlementFromDistributionLiabilityAndSettlement() {
        var ledger = new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0);
        ledger.append(movement("m1", "p1", PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT, "100", 1));
        ledger.append(movement("m2", "p1", PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION, "60", 2));
        ledger.append(movement("m3", "p1", PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_SETTLEMENT, "20", 3));
        assertEquals(new BigDecimal("100"), ledger.profitEntitlement("p1"));
        assertEquals(new BigDecimal("40"), ledger.distributionLiability("p1"));
    }

    @Test void rejectsCapitalReturnBeyondContribution() {
        var ledger = new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0);
        ledger.append(movement("m1", "p1", PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, "10", 1));
        ledger.append(movement("m2", "p1", PartnerEconomicMovement.MovementType.CAPITAL_RETURN, "11", 2));
        assertThrows(IllegalStateException.class, () -> ledger.capitalBalance("p1"));
    }

    private static PartnerEconomicMovement movement(String id, String party,
            PartnerEconomicMovement.MovementType type, String amount, long sequence) {
        return new PartnerEconomicMovement(id, "t1", "c1", "a1", 1, party, type,
                new BigDecimal(amount), "IDR", 0, "source-" + id, hash(), "evidence-" + id, sequence, NOW);
    }

    private static String hash() { return "a".repeat(64); }
}

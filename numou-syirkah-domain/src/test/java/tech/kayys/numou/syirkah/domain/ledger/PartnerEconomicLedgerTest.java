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
        ledger.append(movement("m1", "partner-1", PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null, "100000", 1));
        ledger.append(movement("m2", "partner-1", PartnerEconomicMovement.MovementType.CAPITAL_RETURN, null, "25000", 2));
        assertEquals(new BigDecimal("75000"), ledger.capitalBalance("partner-1"));
        assertEquals(2, ledger.lastSequence());
        assertEquals(2, ledger.movements().size());
        assertThrows(UnsupportedOperationException.class, () -> ledger.movements().clear());
    }

    @Test void preventsSequenceGapsAndDuplicateMovementIds() {
        var ledger = new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0);
        assertThrows(IllegalArgumentException.class, () -> ledger.append(movement("m1", "p1",
                PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null, "1", 2)));
        ledger.append(movement("m1", "p1", PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null, "1", 1));
        assertThrows(IllegalArgumentException.class, () -> ledger.append(movement("m1", "p1",
                PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null, "1", 2)));
    }

    @Test void rejectsCrossTenantAndCurrencyMovement() {
        var ledger = new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0);
        var foreign = new PartnerEconomicMovement("m1", "t2", "c1", "a1", 1, "p1",
                PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null, new BigDecimal("1"),
                "IDR", 0, "source", hash(), "evidence", 1, NOW);
        assertThrows(IllegalArgumentException.class, () -> ledger.append(foreign));
    }

    @Test void distinguishesProfitEntitlementFromDistributionLiabilityAndSettlement() {
        var ledger = new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0);
        ledger.append(movement("m1", "p1", PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT, null, "100", 1));
        ledger.append(new PartnerEconomicMovement("m2", "t1", "c1", "a1", 1, "p1",
                PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION, null,
                new BigDecimal("60"), "IDR", 0, "distribution-entitlement:m1", hash(),
                "distribution-evidence", 2, NOW));
        ledger.append(movement("m3", "p1", PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_SETTLEMENT, null, "20", 3));
        assertEquals(new BigDecimal("100"), ledger.profitEntitlement("p1"));
        assertEquals(new BigDecimal("40"), ledger.distributionLiability("p1"));
    }

    @Test void rejectsCapitalReturnBeyondContribution() {
        var ledger = new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0);
        ledger.append(movement("m1", "p1", PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null, "10", 1));
        ledger.append(movement("m2", "p1", PartnerEconomicMovement.MovementType.CAPITAL_RETURN, null, "11", 2));
        assertThrows(IllegalStateException.class, () -> ledger.capitalBalance("p1"));
    }

    @Test void reversalReferencesTargetAndRestoresCapitalWithoutMutatingHistory() {
        var ledger = new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0);
        ledger.append(movement("m1", "p1", PartnerEconomicMovement.MovementType.CAPITAL_CONTRIBUTION, null, "100", 1));
        ledger.append(movement("m2", "p1", PartnerEconomicMovement.MovementType.REVERSAL, "m1", "30", 2));
        assertEquals(new BigDecimal("70"), ledger.capitalBalance("p1"));
        assertEquals(2, ledger.movements().size());
        assertEquals("m1", ledger.movements().get(1).reversalOfMovementId());
    }

    @Test void allowsPartialReversalsButRejectsOverReversalAndWrongParty() {
        var ledger = new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0);
        ledger.append(movement("m1", "p1", PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT, null, "100", 1));
        ledger.append(movement("m2", "p1", PartnerEconomicMovement.MovementType.REVERSAL, "m1", "40", 2));
        ledger.append(movement("m3", "p1", PartnerEconomicMovement.MovementType.REVERSAL, "m1", "60", 3));
        assertEquals(new BigDecimal("0"), ledger.profitEntitlement("p1"));
        assertThrows(IllegalArgumentException.class, () -> ledger.append(movement("m4", "p1",
                PartnerEconomicMovement.MovementType.REVERSAL, "m1", "1", 4)));
        assertThrows(IllegalArgumentException.class, () -> ledger.append(movement("m5", "p2",
                PartnerEconomicMovement.MovementType.REVERSAL, "m1", "1", 4)));
    }

    @Test void rejectsUnknownAndReversalOfReversalTargets() {
        var ledger = new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0);
        assertThrows(IllegalArgumentException.class, () -> ledger.append(movement("m1", "p1",
                PartnerEconomicMovement.MovementType.REVERSAL, "missing", "1", 1)));
        ledger.append(movement("m1", "p1", PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT, null, "10", 1));
        ledger.append(movement("m2", "p1", PartnerEconomicMovement.MovementType.REVERSAL, "m1", "1", 2));
        assertThrows(IllegalArgumentException.class, () -> ledger.append(movement("m3", "p1",
                PartnerEconomicMovement.MovementType.REVERSAL, "m2", "1", 3)));
    }

    @Test void validatesLiabilitySettlementDoesNotExceedRecognition() {
        var ledger = new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0);
        ledger.append(movement("m0", "p1", PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT, null, "50", 1));
        ledger.append(new PartnerEconomicMovement("m1", "t1", "c1", "a1", 1, "p1",
                PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION, null,
                new BigDecimal("50"), "IDR", 0, "distribution-entitlement:m0", hash(),
                "distribution-evidence", 2, NOW));
        ledger.append(movement("m2", "p1", PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_SETTLEMENT, null, "60", 3));
        assertThrows(IllegalStateException.class, () -> ledger.distributionLiability("p1"));
    }

    @Test void rejectsPersistedHistoryThatWasNotStoredInSequenceOrder() {
        var first = movement("m1", "p1", PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT, null, "1", 1);
        var second = movement("m2", "p1", PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT, null, "1", 2);
        assertThrows(IllegalArgumentException.class, () -> new PartnerEconomicLedger("t1", "c1", "a1", "IDR", 0,
                List.of(second, first)));
    }

    private static PartnerEconomicMovement movement(String id, String party,
            PartnerEconomicMovement.MovementType type, String reversalOf, String amount, long sequence) {
        return new PartnerEconomicMovement(id, "t1", "c1", "a1", 1, party, type, reversalOf,
                new BigDecimal(amount), "IDR", 0, "source-" + id, hash(), "evidence-" + id, sequence, NOW);
    }

    private static String hash() { return "a".repeat(64); }
}

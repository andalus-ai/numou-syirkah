package tech.kayys.numou.syirkah.domain.distribution;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.*;

class PartnerDistributionObligationTest {
    private static final Instant RECOGNIZED = Instant.parse("2027-01-01T00:00:00Z");
    private static final String HASH = "a".repeat(64);

    @Test
    void recognitionIsNotSettlementAndOutstandingStartsAtFullAmount() {
        var obligation = obligation("100.00");
        assertEquals(PartnerDistributionObligation.Status.OPEN, obligation.status());
        assertEquals(new BigDecimal("100.00"), obligation.outstandingAmount());
        assertEquals(new BigDecimal("0.00"), obligation.settledAmount());
    }

    @Test
    void supportsPartialAndFullSettlementWithIdempotentReplay() {
        var obligation = obligation("100.00");
        var first = settlement("payment-1", "40.00", "bank-ref-1");
        var partiallySettled = obligation.settle(first);
        assertEquals(PartnerDistributionObligation.Status.PARTIALLY_SETTLED, partiallySettled.status());
        assertEquals(new BigDecimal("60.00"), partiallySettled.outstandingAmount());
        assertSame(partiallySettled, partiallySettled.settle(first));

        var settled = partiallySettled.settle(settlement("payment-2", "60.00", "bank-ref-2"));
        assertEquals(PartnerDistributionObligation.Status.SETTLED, settled.status());
        assertEquals(new BigDecimal("0.00"), settled.outstandingAmount());
    }

    @Test
    void rejectsOverSettlementAndSettlementIdempotencyKeyReuse() {
        var obligation = obligation("100.00").settle(settlement("payment-1", "70.00", "bank-ref-1"));
        assertThrows(IllegalArgumentException.class,
                () -> obligation.settle(settlement("payment-2", "31.00", "bank-ref-2")));
        assertThrows(IllegalStateException.class,
                () -> obligation.settle(settlement("payment-1", "70.00", "different-ref")));
    }

    @Test
    void cancellationIsOnlyAllowedBeforeAnySettlement() {
        var obligation = obligation("100.00");
        var cancelled = obligation.cancel("cancel-1", "distribution withdrawn", RECOGNIZED.plusSeconds(5));
        assertEquals(PartnerDistributionObligation.Status.CANCELLED, cancelled.status());
        assertEquals(new BigDecimal("0.00"), cancelled.outstandingAmount());
        assertSame(cancelled, cancelled.cancel("cancel-1", "distribution withdrawn", RECOGNIZED.plusSeconds(5)));
        assertThrows(IllegalStateException.class,
                () -> cancelled.settle(settlement("payment-1", "1.00", "bank-ref-1")));

        var partiallySettled = obligation.settle(settlement("payment-1", "10.00", "bank-ref-1"));
        assertThrows(IllegalStateException.class,
                () -> partiallySettled.cancel("cancel-2", "withdrawn", RECOGNIZED.plusSeconds(5)));
    }

    @Test
    void enforcesCurrencyPrecisionAndSettlementChronology() {
        assertThrows(IllegalArgumentException.class, () -> obligation("10.001"));
        var obligation = obligation("10.00");
        assertThrows(IllegalArgumentException.class,
                () -> obligation.settle(new PartnerDistributionObligation.Settlement(
                        "payment-1", "bank-ref-1", new BigDecimal("1.00"), "USD", 2,
                        RECOGNIZED.plusSeconds(1))));
        assertThrows(IllegalArgumentException.class,
                () -> obligation.settle(new PartnerDistributionObligation.Settlement(
                        "payment-1", "bank-ref-1", new BigDecimal("1.00"), "IDR", 0,
                        RECOGNIZED.minusSeconds(1))));
    }

    @Test
    void obligationKeepsCalculationAndDistributionDecisionProvenance() {
        var obligation = obligation("100.00");
        assertEquals("calc-1", obligation.sourceCalculationId());
        assertEquals(HASH, obligation.sourceCalculationHash());
        assertEquals("distribution-decision-1", obligation.distributionDecisionId());
        assertEquals("2027-01", obligation.periodRef());
        assertEquals("partner-1", obligation.partyId());
    }

    private static PartnerDistributionObligation obligation(String amount) {
        return PartnerDistributionObligation.recognize("obligation-1", "tenant-1", "company-1",
                "agreement-1", 3, "partner-1", "calc-1", HASH, "distribution-decision-1",
                "2027-01", new BigDecimal(amount), "IDR", 2, RECOGNIZED, RECOGNIZED.plusSeconds(86400));
    }

    private static PartnerDistributionObligation.Settlement settlement(
            String id, String amount, String externalReference) {
        return new PartnerDistributionObligation.Settlement(id, externalReference,
                new BigDecimal(amount), "IDR", 2, RECOGNIZED.plusSeconds(60));
    }
}

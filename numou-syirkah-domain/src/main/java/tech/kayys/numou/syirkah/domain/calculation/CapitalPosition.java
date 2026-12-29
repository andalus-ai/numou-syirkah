package tech.kayys.numou.syirkah.domain.calculation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.Objects;

/** Verified partner capital-at-risk position as of the calculation period end. */
public record CapitalPosition(
        String partyId,
        BigDecimal amountAtRisk,
        String currencyCode,
        int currencyScale,
        LocalDate asOfDate,
        String evidenceRef) {

    public CapitalPosition {
        partyId = required(partyId, "partyId");
        Objects.requireNonNull(amountAtRisk, "amountAtRisk");
        if (amountAtRisk.signum() < 0) throw new IllegalArgumentException("amountAtRisk must not be negative");
        currencyCode = required(currencyCode, "currencyCode").toUpperCase(java.util.Locale.ROOT);
        if (!currencyCode.matches("[A-Z]{3}")) throw new IllegalArgumentException("currencyCode must use ISO-4217 form");
        if (currencyScale < 0 || currencyScale > 6) throw new IllegalArgumentException("currencyScale must be between 0 and 6");
        try { amountAtRisk = amountAtRisk.setScale(currencyScale, RoundingMode.UNNECESSARY); }
        catch (ArithmeticException ex) { throw new IllegalArgumentException("amountAtRisk exceeds currency scale", ex); }
        Objects.requireNonNull(asOfDate, "asOfDate");
        evidenceRef = required(evidenceRef, "evidenceRef");
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        String normalized = value.trim();
        if (normalized.isEmpty()) throw new IllegalArgumentException(name + " must not be blank");
        return normalized;
    }
}

package tech.kayys.numou.syirkah.domain.calculation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

/** Reconciled period totals supplied by Finance; costs are non-negative amounts. */
public record FinancialResult(
        LocalDate periodStart,
        LocalDate periodEnd,
        String currencyCode,
        int currencyScale,
        BigDecimal revenue,
        BigDecimal directCosts,
        BigDecimal operatingCosts,
        BigDecimal otherCosts,
        List<String> evidenceRefs) {

    public FinancialResult {
        Objects.requireNonNull(periodStart, "periodStart");
        Objects.requireNonNull(periodEnd, "periodEnd");
        if (periodEnd.isBefore(periodStart)) throw new IllegalArgumentException("periodEnd precedes periodStart");
        currencyCode = required(currencyCode, "currencyCode").toUpperCase(java.util.Locale.ROOT);
        if (!currencyCode.matches("[A-Z]{3}")) throw new IllegalArgumentException("currencyCode must use ISO-4217 form");
        if (currencyScale < 0 || currencyScale > 6) throw new IllegalArgumentException("currencyScale must be between 0 and 6");
        revenue = amount(revenue, currencyScale, "revenue");
        directCosts = amount(directCosts, currencyScale, "directCosts");
        operatingCosts = amount(operatingCosts, currencyScale, "operatingCosts");
        otherCosts = amount(otherCosts, currencyScale, "otherCosts");
        evidenceRefs = List.copyOf(Objects.requireNonNull(evidenceRefs, "evidenceRefs")).stream()
                .map(ref -> required(ref, "evidenceRef")).distinct().sorted().toList();
        if (evidenceRefs.isEmpty()) throw new IllegalArgumentException("At least one reconciled financial evidence reference is required");
    }

    public BigDecimal netResult() {
        return revenue.subtract(directCosts).subtract(operatingCosts).subtract(otherCosts)
                .setScale(currencyScale, RoundingMode.UNNECESSARY);
    }

    private static BigDecimal amount(BigDecimal value, int scale, String name) {
        Objects.requireNonNull(value, name);
        if (value.signum() < 0) throw new IllegalArgumentException(name + " must not be negative");
        try { return value.setScale(scale, RoundingMode.UNNECESSARY); }
        catch (ArithmeticException ex) { throw new IllegalArgumentException(name + " exceeds currency scale", ex); }
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        String normalized = value.trim();
        if (normalized.isEmpty()) throw new IllegalArgumentException(name + " must not be blank");
        return normalized;
    }
}

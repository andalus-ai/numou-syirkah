package tech.kayys.numou.syirkah.domain.agreement;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Objects;

/** Exact contractual profit-sharing ratio represented in basis points. */
public record ProfitSharingRatio(int basisPoints) {
    public static final int TOTAL_BASIS_POINTS = 10_000;

    public ProfitSharingRatio {
        if (basisPoints < 0 || basisPoints > TOTAL_BASIS_POINTS) {
            throw new IllegalArgumentException("basisPoints must be between 0 and 10000");
        }
    }

    public static ProfitSharingRatio ofPercent(BigDecimal percentage) {
        Objects.requireNonNull(percentage, "percentage");
        if (percentage.signum() < 0 || percentage.compareTo(new BigDecimal("100")) > 0) {
            throw new IllegalArgumentException("percentage must be between 0 and 100");
        }
        try {
            return new ProfitSharingRatio(
                    percentage.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).intValueExact());
        } catch (ArithmeticException ex) {
            throw new IllegalArgumentException("percentage precision cannot exceed 2 decimal places", ex);
        }
    }

    public BigDecimal percentage() {
        return BigDecimal.valueOf(basisPoints, 2);
    }
}

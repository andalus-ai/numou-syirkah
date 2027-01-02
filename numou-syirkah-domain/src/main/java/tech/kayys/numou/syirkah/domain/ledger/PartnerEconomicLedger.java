package tech.kayys.numou.syirkah.domain.ledger;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * In-memory rules for an append-only agreement economic stream. Persisted
 * history must be supplied in original sequence order; this aggregate refuses
 * to silently repair or reorder an invalid event stream.
 */
public final class PartnerEconomicLedger {
    private final String tenantId;
    private final String companyId;
    private final String agreementId;
    private final String currencyCode;
    private final int currencyScale;
    private final List<PartnerEconomicMovement> movements;
    private final Map<String, PartnerEconomicMovement> movementsById;
    private final Map<String, BigDecimal> reversedAmounts;
    private long lastSequence;

    public PartnerEconomicLedger(String tenantId, String companyId, String agreementId,
            String currencyCode, int currencyScale) {
        this(tenantId, companyId, agreementId, currencyCode, currencyScale, List.of());
    }

    public PartnerEconomicLedger(String tenantId, String companyId, String agreementId,
            String currencyCode, int currencyScale, List<PartnerEconomicMovement> history) {
        this.tenantId = required(tenantId, "tenantId");
        this.companyId = required(companyId, "companyId");
        this.agreementId = required(agreementId, "agreementId");
        this.currencyCode = required(currencyCode, "currencyCode");
        this.currencyScale = currencyScale;
        if (currencyScale < 0 || currencyScale > 9) throw new IllegalArgumentException("currencyScale must be between 0 and 9");
        this.movements = new ArrayList<>();
        this.movementsById = new HashMap<>();
        this.reversedAmounts = new HashMap<>();
        this.lastSequence = 0;
        for (PartnerEconomicMovement movement : Objects.requireNonNull(history, "history")) append(movement);
    }

    public void append(PartnerEconomicMovement movement) {
        Objects.requireNonNull(movement, "movement");
        if (!tenantId.equals(movement.tenantId()) || !companyId.equals(movement.companyId())
                || !agreementId.equals(movement.agreementId())) {
            throw new IllegalArgumentException("movement belongs to a different tenant, company or agreement");
        }
        if (!currencyCode.equals(movement.currencyCode()) || currencyScale != movement.currencyScale()) {
            throw new IllegalArgumentException("movement currency does not match ledger");
        }
        if (movement.aggregateSequence() != lastSequence + 1) {
            throw new IllegalArgumentException("movement sequence must be contiguous; expected " + (lastSequence + 1));
        }
        if (movementsById.containsKey(movement.movementId())) throw new IllegalArgumentException("duplicate movement ID");

        if (movement.type() == PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION
                || movement.type() == PartnerEconomicMovement.MovementType.RETAINED_PROFIT_ALLOCATION) {
            String prefix = "distribution-entitlement:";
            if (!movement.sourceReference().startsWith(prefix) || movement.sourceReference().length() == prefix.length()) {
                throw new IllegalArgumentException("distribution and retention movements must identify their source entitlement");
            }
            String sourceId = movement.sourceReference().substring(prefix.length());
            PartnerEconomicMovement source = movementsById.get(sourceId);
            if (source == null || source.type() != PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT
                    || !source.partyId().equals(movement.partyId())
                    || source.agreementRevision() != movement.agreementRevision()
                    || !source.sourceContentHash().equals(movement.sourceContentHash())) {
                throw new IllegalArgumentException("distribution movement provenance must match its source profit entitlement");
            }
            if (movement.amount().compareTo(availableForDistribution(sourceId)) > 0) {
                throw new IllegalArgumentException("distribution and retention exceed the remaining source entitlement");
            }
        }

        PartnerEconomicMovement reversalTarget = null;
        if (movement.type() == PartnerEconomicMovement.MovementType.REVERSAL) {
            reversalTarget = movementsById.get(movement.reversalOfMovementId());
            if (reversalTarget == null) throw new IllegalArgumentException("reversal target must be an earlier movement in this ledger");
            if (reversalTarget.type() == PartnerEconomicMovement.MovementType.REVERSAL) {
                throw new IllegalArgumentException("a reversal cannot reverse another reversal");
            }
            if (!reversalTarget.partyId().equals(movement.partyId())) {
                throw new IllegalArgumentException("reversal party must match target movement");
            }
            BigDecimal alreadyReversed = reversedAmounts.getOrDefault(reversalTarget.movementId(), zero());
            if (alreadyReversed.add(movement.amount()).compareTo(reversalTarget.amount()) > 0) {
                throw new IllegalArgumentException("cumulative reversals exceed target movement amount");
            }
            if (reversalTarget.type() == PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT) {
                String entitlementReference = "distribution-entitlement:" + reversalTarget.movementId();
                BigDecimal allocated = movements.stream()
                        .filter(m -> (m.type() == PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION
                                || m.type() == PartnerEconomicMovement.MovementType.RETAINED_PROFIT_ALLOCATION)
                                && entitlementReference.equals(m.sourceReference()))
                        .map(this::effectiveAmount).reduce(zero(), BigDecimal::add);
                if (effectiveAmount(reversalTarget).subtract(movement.amount())
                        .compareTo(allocated) < 0) {
                    throw new IllegalArgumentException(
                            "profit entitlement cannot be reversed below already recognized/retained allocations");
                }
            }
        }

        // Validate the prospective event before mutating aggregate state.
        if (reversalTarget != null) {
            BigDecimal nextReversed = reversedAmounts.getOrDefault(reversalTarget.movementId(), zero()).add(movement.amount());
            if (nextReversed.compareTo(reversalTarget.amount()) > 0) {
                throw new IllegalArgumentException("cumulative reversals exceed target movement amount");
            }
            reversedAmounts.put(reversalTarget.movementId(), nextReversed);
        }
        movements.add(movement);
        movementsById.put(movement.movementId(), movement);
        lastSequence = movement.aggregateSequence();
    }

    public List<PartnerEconomicMovement> movements() { return List.copyOf(movements); }
    public long lastSequence() { return lastSequence; }

    public BigDecimal capitalBalance(String partyId) {
        BigDecimal balance = zero();
        for (PartnerEconomicMovement movement : movements) {
            if (!movement.partyId().equals(partyId) || movement.type() == PartnerEconomicMovement.MovementType.REVERSAL) continue;
            BigDecimal amount = effectiveAmount(movement);
            if (movement.increasesCapital()) balance = balance.add(amount);
            if (movement.decreasesCapital()) balance = balance.subtract(amount);
        }
        if (balance.signum() < 0) throw new IllegalStateException("capital return exceeds contributed capital for party " + partyId);
        return balance;
    }

    public BigDecimal profitEntitlement(String partyId) {
        BigDecimal result = effectiveSum(partyId, PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT);
        if (result.signum() < 0) throw new IllegalStateException("profit entitlement cannot be negative");
        return result;
    }

    public BigDecimal distributionLiability(String partyId) {
        BigDecimal recognized = effectiveSum(partyId, PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION);
        BigDecimal settled = effectiveSum(partyId, PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_SETTLEMENT);
        if (settled.compareTo(recognized) > 0) throw new IllegalStateException("distribution settlements exceed recognized liability");
        return recognized.subtract(settled);
    }

    /**
     * Returns the still-unallocated amount of one profit entitlement.
     * Recognition and retention movements must reference the source entitlement
     * with sourceReference "distribution-entitlement:<movementId>".
     */
    public BigDecimal availableForDistribution(String entitlementMovementId) {
        Objects.requireNonNull(entitlementMovementId, "entitlementMovementId");
        PartnerEconomicMovement entitlement = movementsById.get(entitlementMovementId);
        if (entitlement == null || entitlement.type() != PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT) {
            throw new IllegalArgumentException("source must be an existing profit entitlement movement");
        }
        BigDecimal allocated = movements.stream()
                .filter(m -> m.type() == PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION
                        || m.type() == PartnerEconomicMovement.MovementType.RETAINED_PROFIT_ALLOCATION)
                .filter(m -> ("distribution-entitlement:" + entitlementMovementId).equals(m.sourceReference()))
                .map(this::effectiveAmount)
                .reduce(zero(), BigDecimal::add);
        BigDecimal available = effectiveAmount(entitlement).subtract(allocated);
        if (available.signum() < 0) {
            throw new IllegalStateException("distribution and retention allocations exceed source entitlement");
        }
        return available;
    }

    private BigDecimal effectiveSum(String partyId, PartnerEconomicMovement.MovementType type) {
        return movements.stream().filter(m -> m.partyId().equals(partyId) && m.type() == type)
                .map(this::effectiveAmount).reduce(zero(), BigDecimal::add);
    }

    private BigDecimal effectiveAmount(PartnerEconomicMovement movement) {
        return movement.amount().subtract(reversedAmounts.getOrDefault(movement.movementId(), zero()));
    }

    private BigDecimal zero() { return BigDecimal.ZERO.setScale(currencyScale); }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.trim();
    }
}

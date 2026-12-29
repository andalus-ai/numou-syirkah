package tech.kayys.numou.syirkah.domain.ledger;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * In-memory aggregate rules for an append-only agreement economic stream.
 * Durable concurrency, idempotency and tenant isolation are enforced by the
 * application/persistence transaction, not by this aggregate alone.
 */
public final class PartnerEconomicLedger {
    private final String tenantId;
    private final String companyId;
    private final String agreementId;
    private final String currencyCode;
    private final int currencyScale;
    private final List<PartnerEconomicMovement> movements;
    private final Set<String> movementIds;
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
        this.movementIds = new HashSet<>();
        this.lastSequence = 0;
        Objects.requireNonNull(history, "history").stream()
                .sorted(java.util.Comparator.comparingLong(PartnerEconomicMovement::aggregateSequence))
                .forEach(this::append);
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
        if (!movementIds.add(movement.movementId())) throw new IllegalArgumentException("duplicate movement ID");
        movements.add(movement);
        lastSequence = movement.aggregateSequence();
    }

    public List<PartnerEconomicMovement> movements() { return List.copyOf(movements); }
    public long lastSequence() { return lastSequence; }

    public BigDecimal capitalBalance(String partyId) {
        BigDecimal balance = BigDecimal.ZERO.setScale(currencyScale);
        for (PartnerEconomicMovement movement : movements) {
            if (!movement.partyId().equals(partyId)) continue;
            if (movement.increasesCapital()) balance = balance.add(movement.amount());
            if (movement.decreasesCapital()) balance = balance.subtract(movement.amount());
        }
        if (balance.signum() < 0) throw new IllegalStateException("capital return exceeds contributed capital for party " + partyId);
        return balance;
    }

    public BigDecimal profitEntitlement(String partyId) {
        return sum(partyId, PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT)
                .subtract(sum(partyId, PartnerEconomicMovement.MovementType.REVERSAL));
    }

    public BigDecimal distributionLiability(String partyId) {
        return sum(partyId, PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION)
                .subtract(sum(partyId, PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_SETTLEMENT));
    }

    private BigDecimal sum(String partyId, PartnerEconomicMovement.MovementType type) {
        return movements.stream().filter(m -> m.partyId().equals(partyId) && m.type() == type)
                .map(PartnerEconomicMovement::amount).reduce(BigDecimal.ZERO.setScale(currencyScale), BigDecimal::add);
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.trim();
    }
}

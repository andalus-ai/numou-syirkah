package tech.kayys.numou.syirkah.domain.ledger;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Locale;
import java.util.Objects;

/**
 * Immutable Syirkah economic fact. A reversal is a new fact explicitly linked
 * to the movement it compensates; it never mutates or deletes historical facts.
 */
public record PartnerEconomicMovement(
        String movementId,
        String tenantId,
        String companyId,
        String agreementId,
        int agreementRevision,
        String partyId,
        MovementType type,
        String reversalOfMovementId,
        BigDecimal amount,
        String currencyCode,
        int currencyScale,
        String sourceReference,
        String sourceContentHash,
        String evidenceReference,
        long aggregateSequence,
        Instant occurredAt) {

    public enum MovementType {
        CAPITAL_CONTRIBUTION,
        CAPITAL_RETURN,
        PROFIT_ENTITLEMENT,
        LOSS_ALLOCATION,
        RETAINED_PROFIT_ALLOCATION,
        DISTRIBUTION_LIABILITY_RECOGNITION,
        DISTRIBUTION_LIABILITY_SETTLEMENT,
        REVERSAL
    }

    public PartnerEconomicMovement {
        movementId = required(movementId, "movementId");
        tenantId = required(tenantId, "tenantId");
        companyId = required(companyId, "companyId");
        agreementId = required(agreementId, "agreementId");
        if (agreementRevision < 1) throw new IllegalArgumentException("agreementRevision must be positive");
        partyId = required(partyId, "partyId");
        Objects.requireNonNull(type, "type");
        if (type == MovementType.REVERSAL) {
            reversalOfMovementId = required(reversalOfMovementId, "reversalOfMovementId");
        } else if (reversalOfMovementId != null && !reversalOfMovementId.isBlank()) {
            throw new IllegalArgumentException("only REVERSAL may reference reversalOfMovementId");
        } else {
            reversalOfMovementId = null;
        }
        Objects.requireNonNull(amount, "amount");
        if (amount.signum() <= 0) throw new IllegalArgumentException("movement amount must be positive");
        if (currencyScale < 0 || currencyScale > 9) throw new IllegalArgumentException("currencyScale must be between 0 and 9");
        try { amount = amount.setScale(currencyScale, RoundingMode.UNNECESSARY); }
        catch (ArithmeticException ex) { throw new IllegalArgumentException("amount exceeds currency precision", ex); }
        currencyCode = required(currencyCode, "currencyCode").toUpperCase(Locale.ROOT);
        if (!currencyCode.matches("[A-Z]{3}")) throw new IllegalArgumentException("currencyCode must be ISO-4217 form");
        sourceReference = required(sourceReference, "sourceReference");
        sourceContentHash = required(sourceContentHash, "sourceContentHash").toLowerCase(Locale.ROOT);
        if (!sourceContentHash.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("sourceContentHash must be SHA-256 hex");
        evidenceReference = required(evidenceReference, "evidenceReference");
        if (aggregateSequence < 1) throw new IllegalArgumentException("aggregateSequence must be positive");
        Objects.requireNonNull(occurredAt, "occurredAt");
    }

    public boolean increasesCapital() { return type == MovementType.CAPITAL_CONTRIBUTION; }
    public boolean decreasesCapital() { return type == MovementType.CAPITAL_RETURN; }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        return value.trim();
    }
}

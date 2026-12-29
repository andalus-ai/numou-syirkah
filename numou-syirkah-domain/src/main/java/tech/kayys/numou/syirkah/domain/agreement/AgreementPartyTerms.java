package tech.kayys.numou.syirkah.domain.agreement;

import java.util.Objects;

/** Immutable partner terms belonging to exactly one agreement revision. */
public record AgreementPartyTerms(
        String partyId,
        SyirkahPartyRole role,
        ProfitSharingRatio profitSharingRatio) {

    public AgreementPartyTerms {
        partyId = required(partyId, "partyId");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(profitSharingRatio, "profitSharingRatio");
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        String normalized = value.trim();
        if (normalized.isEmpty()) throw new IllegalArgumentException(name + " must not be blank");
        return normalized;
    }
}

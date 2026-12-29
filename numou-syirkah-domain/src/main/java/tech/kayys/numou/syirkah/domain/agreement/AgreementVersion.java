package tech.kayys.numou.syirkah.domain.agreement;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Currency;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable approved agreement revision. A change to parties, nisbah, policy,
 * or effective dates creates a new revision; historical revisions are retained.
 */
public record AgreementVersion(
        String agreementId,
        int revision,
        SyirkahType type,
        LocalDate effectiveFrom,
        LocalDate effectiveUntil,
        String currencyCode,
        int currencyScale,
        LossAllocationMode lossAllocationMode,
        String lossPolicyId,
        String lossPolicyVersion,
        String policyApprovalReference,
        String agreementEvidenceId,
        String approvedBy,
        Instant approvedAt,
        List<AgreementPartyTerms> parties) {

    public AgreementVersion {
        agreementId = required(agreementId, "agreementId");
        if (revision < 1) throw new IllegalArgumentException("revision must be positive");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(effectiveFrom, "effectiveFrom");
        if (effectiveUntil != null && effectiveUntil.isBefore(effectiveFrom)) {
            throw new IllegalArgumentException("effectiveUntil must not precede effectiveFrom");
        }
        currencyCode = normalizeCurrency(currencyCode);
        if (currencyScale < 0 || currencyScale > 6) {
            throw new IllegalArgumentException("currencyScale must be between 0 and 6");
        }
        Objects.requireNonNull(lossAllocationMode, "lossAllocationMode");
        lossPolicyId = required(lossPolicyId, "lossPolicyId");
        lossPolicyVersion = required(lossPolicyVersion, "lossPolicyVersion");
        policyApprovalReference = required(policyApprovalReference, "policyApprovalReference");
        agreementEvidenceId = required(agreementEvidenceId, "agreementEvidenceId");
        approvedBy = required(approvedBy, "approvedBy");
        Objects.requireNonNull(approvedAt, "approvedAt");
        parties = List.copyOf(Objects.requireNonNull(parties, "parties"));

        if (parties.size() < 2) throw new IllegalArgumentException("A Syirkah agreement requires at least two parties");
        Set<String> partyIds = new HashSet<>();
        int totalNisbah = 0;
        for (AgreementPartyTerms party : parties) {
            if (!partyIds.add(party.partyId())) {
                throw new IllegalArgumentException("Duplicate partyId: " + party.partyId());
            }
            totalNisbah = Math.addExact(totalNisbah, party.profitSharingRatio().basisPoints());
        }
        if (totalNisbah != ProfitSharingRatio.TOTAL_BASIS_POINTS) {
            throw new IllegalArgumentException("Agreement nisbah must total exactly 100.00%; got basis points=" + totalNisbah);
        }

        if (lossAllocationMode == LossAllocationMode.CAPITAL_PROVIDER_ONLY && type != SyirkahType.MUDHARABAH) {
            throw new IllegalArgumentException("CAPITAL_PROVIDER_ONLY requires an explicitly modeled Mudharabah agreement");
        }
        if ((type == SyirkahType.ABDAN || type == SyirkahType.WUJUH || type == SyirkahType.MUFAWADHAH)
                && lossAllocationMode != LossAllocationMode.MANUAL_REVIEW_REQUIRED) {
            throw new IllegalArgumentException(type + " requires a separately approved structure-specific loss policy");
        }
        if (type == SyirkahType.MUDHARABAH) {
            boolean capitalProvider = parties.stream().anyMatch(p -> p.role().contributesCapitalByRole());
            boolean manager = parties.stream().anyMatch(p -> p.role().managesBusinessByRole());
            if (!capitalProvider || !manager) {
                throw new IllegalArgumentException("Mudharabah requires a capital provider and a managing/working partner");
            }
            if (lossAllocationMode == LossAllocationMode.CAPITAL_PROPORTION) {
                throw new IllegalArgumentException("Mudharabah cannot use generic capital-proportion loss allocation");
            }
        }
    }

    public boolean isEffectiveOn(LocalDate date) {
        Objects.requireNonNull(date, "date");
        return !date.isBefore(effectiveFrom)
                && (effectiveUntil == null || !date.isAfter(effectiveUntil));
    }

    public AgreementPartyTerms party(String partyId) {
        return parties.stream().filter(p -> p.partyId().equals(partyId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Party is not part of agreement revision: " + partyId));
    }

    private static String normalizeCurrency(String code) {
        String normalized = required(code, "currencyCode").toUpperCase(Locale.ROOT);
        try {
            Currency.getInstance(normalized);
            return normalized;
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Unsupported ISO-4217 currency code: " + normalized, ex);
        }
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        String normalized = value.trim();
        if (normalized.isEmpty()) throw new IllegalArgumentException(name + " must not be blank");
        return normalized;
    }
}

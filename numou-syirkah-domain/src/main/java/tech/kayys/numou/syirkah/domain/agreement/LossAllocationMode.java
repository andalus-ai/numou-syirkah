package tech.kayys.numou.syirkah.domain.agreement;

/** A pinned policy choice; manual review intentionally disables automatic allocation. */
public enum LossAllocationMode {
    CAPITAL_PROVIDER_ONLY,
    CAPITAL_PROPORTION,
    MANUAL_REVIEW_REQUIRED
}

package tech.kayys.numou.syirkah.application.governance;

import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;
import java.util.Optional;

/** Resolves the immutable calculation from Syirkah's authoritative snapshot store. */
@FunctionalInterface
public interface CalculationSnapshotLookupPort {
    Optional<CalculationSnapshot> find(String tenantId, String calculationId);
}

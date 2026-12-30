package tech.kayys.numou.syirkah.application.governance;

import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

/**
 * Durable, immutable store for authoritative Syirkah calculation snapshots.
 * A calculation identity may be stored once; replay is accepted only for the
 * exact same content hash.
 */
public interface CalculationSnapshotStore extends CalculationSnapshotLookupPort {
    StoreResult store(CalculationSnapshot snapshot);

    enum StoreResult { STORED, ALREADY_STORED }
}

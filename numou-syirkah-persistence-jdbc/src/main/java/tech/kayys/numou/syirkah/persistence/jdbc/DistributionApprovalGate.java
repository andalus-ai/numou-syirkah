package tech.kayys.numou.syirkah.persistence.jdbc;

import tech.kayys.numou.syirkah.application.distribution.DistributionLiabilityRecognitionStore;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Transaction-bound gate. Implementations must verify the exact, current
 * Governance approval for this distribution decision using the supplied
 * connection; opening another connection would reintroduce a revocation race.
 */
@FunctionalInterface
public interface DistributionApprovalGate {
    void assertApproved(Connection connection,
                        DistributionLiabilityRecognitionStore.RecognitionCommand command) throws SQLException;
}

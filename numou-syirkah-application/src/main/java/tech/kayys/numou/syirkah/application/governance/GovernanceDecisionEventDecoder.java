package tech.kayys.numou.syirkah.application.governance;

/** Strict decoder for the allow-listed GovernanceDecisionRecorded v1 JSON envelope. */
@FunctionalInterface
public interface GovernanceDecisionEventDecoder {
    GovernanceDecisionEvent decodeV1(byte[] payload) throws Exception;
}

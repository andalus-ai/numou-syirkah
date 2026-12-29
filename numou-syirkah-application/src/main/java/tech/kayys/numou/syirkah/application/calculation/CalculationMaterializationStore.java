package tech.kayys.numou.syirkah.application.calculation;

import tech.kayys.numou.syirkah.application.ledger.PartnerEconomicLedgerStore;

/**
 * Atomic boundary for applying a calculation to the partner ledger.
 * Implementations must validate durable approval evidence and append all
 * economic movements, idempotency receipt and outbox event in one transaction.
 */
@FunctionalInterface
public interface CalculationMaterializationStore {
    PartnerEconomicLedgerStore.AppendReceipt materialize(
            ApplyCalculationSnapshot application,
            PartnerEconomicLedgerStore.AppendCommand appendCommand);
}

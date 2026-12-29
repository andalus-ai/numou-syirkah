package tech.kayys.numou.syirkah.application.outbox.transport.consumer;

import tech.kayys.numou.syirkah.application.outbox.transport.EventSchemaRegistry;

/**
 * Application composition boundary for consumer business processing.
 *
 * Implementations must commit the inbox deduplication record and all business
 * effects atomically before returning. A duplicate inbox delivery returns
 * DUPLICATE. This interface deliberately does not expose JDBC or broker APIs.
 */
@FunctionalInterface
public interface ConsumerEventProcessor {
    ProcessingResult process(EventSchemaRegistry.ValidatedEvent event) throws Exception;

    enum ProcessingResult { APPLIED, DUPLICATE }
}

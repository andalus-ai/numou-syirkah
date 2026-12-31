package tech.kayys.numou.syirkah.application.outbox.transport.consumer;

import java.time.Duration;
import tech.kayys.numou.syirkah.application.outbox.transport.ReceivedEvent;

/** Broker adapter pull boundary. A null result means the poll timed out with no delivery. */
@FunctionalInterface
public interface ConsumerEventSource {
    EventDelivery receive(Duration timeout) throws Exception;

    interface EventDelivery {
        ReceivedEvent event();

        /** Acknowledge only after the inbox transaction has committed. */
        void acknowledge() throws Exception;

        /** Release/defer a delivery for retry; provider adapters must preserve its event identity. */
        void retry(Duration delay, String reason) throws Exception;

        /**
         * Durably move a permanent failure to quarantine before considering it handled.
         * Implementations must not report success until quarantine persistence is durable.
         */
        void quarantine(String reason, Throwable failure) throws Exception;
    }
}

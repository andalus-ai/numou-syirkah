package tech.kayys.numou.syirkah.application.outbox.transport.consumer;

import java.util.Objects;
import tech.kayys.numou.syirkah.application.outbox.transport.EventSchemaRegistry;

/** Classifies failures without coupling the application module to a broker or database vendor. */
@FunctionalInterface
public interface ConsumerFailureClassifier {
    FailureKind classify(Throwable failure);

    enum FailureKind { RETRYABLE, PERMANENT }

    static ConsumerFailureClassifier conservativeDefault() {
        return failure -> {
            Objects.requireNonNull(failure, "failure");
            if (failure instanceof EventSchemaRegistry.SchemaValidationException
                    || failure instanceof PermanentConsumerFailureException) {
                return FailureKind.PERMANENT;
            }
            // Unknown failures retry by default: dropping a potentially recoverable event is unsafe.
            return FailureKind.RETRYABLE;
        };
    }

    /** Explicit marker for a business failure that must not be retried. */
    final class PermanentConsumerFailureException extends RuntimeException {
        public PermanentConsumerFailureException(String message) { super(message); }
        public PermanentConsumerFailureException(String message, Throwable cause) { super(message, cause); }
    }
}

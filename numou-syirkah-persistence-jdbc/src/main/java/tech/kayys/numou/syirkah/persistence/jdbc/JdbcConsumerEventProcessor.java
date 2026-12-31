package tech.kayys.numou.syirkah.persistence.jdbc;

import java.util.Objects;

import tech.kayys.numou.syirkah.application.outbox.transport.EventSchemaRegistry;
import tech.kayys.numou.syirkah.application.outbox.transport.ReceivedEvent;
import tech.kayys.numou.syirkah.application.outbox.transport.consumer.ConsumerEventProcessor;

/**
 * Composes the application consumer contract with the canonical transactional
 * JDBC inbox. The JDBC connection is intentionally confined to this persistence
 * adapter's handler SPI.
 */
public final class JdbcConsumerEventProcessor implements ConsumerEventProcessor {
    private final JdbcInboxPort inbox;
    private final String consumerName;
    private final JdbcConsumerEventHandler handler;

    public JdbcConsumerEventProcessor(JdbcInboxPort inbox, String consumerName,
                                      JdbcConsumerEventHandler handler) {
        this.inbox = Objects.requireNonNull(inbox, "inbox");
        this.consumerName = required(consumerName, "consumerName");
        this.handler = Objects.requireNonNull(handler, "handler");
    }

    @Override
    public ProcessingResult process(EventSchemaRegistry.ValidatedEvent validated) throws Exception {
        Objects.requireNonNull(validated, "validated");
        ReceivedEvent event = validated.event();
        boolean firstDelivery = inbox.processOnce(
                event.tenantId(), event.companyId(), consumerName, event.eventId(),
                connection -> handler.handle(connection, validated));
        return firstDelivery ? ProcessingResult.APPLIED : ProcessingResult.DUPLICATE;
    }

    private static String required(String value, String name) {
        Objects.requireNonNull(value, name);
        if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
        if (value.length() > 128) throw new IllegalArgumentException(name + " exceeds 128 characters");
        return value;
    }

    @FunctionalInterface
    public interface JdbcConsumerEventHandler {
        /** Execute all durable business writes using this same inbox transaction connection. */
        void handle(java.sql.Connection connection,
                    EventSchemaRegistry.ValidatedEvent event) throws Exception;
    }
}

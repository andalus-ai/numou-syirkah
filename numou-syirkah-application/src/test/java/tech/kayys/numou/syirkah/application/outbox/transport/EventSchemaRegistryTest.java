package tech.kayys.numou.syirkah.application.outbox.transport;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class EventSchemaRegistryTest {
    private ReceivedEvent event(String type, int version, String contentType, byte[] body) {
        return new ReceivedEvent("evt-1", "tenant-1", "company-1", "SyirkahArrangement",
                "arr-1", 4, type, version, Instant.parse("2026-01-01T00:00:00Z"),
                contentType, body);
    }

    @Test
    void validatesExplicitlyRegisteredSchema() throws Exception {
        AtomicInteger validations = new AtomicInteger();
        var registry = EventSchemaRegistry.builder()
                .register("SyirkahArrangementApproved", 2, "application/json",
                        body -> { assertEquals("{\"approved\":true}", new String(body)); validations.incrementAndGet(); })
                .build();

        var validated = registry.validate(event("SyirkahArrangementApproved", 2,
                "application/json", "{\"approved\":true}".getBytes()));

        assertEquals("evt-1", validated.event().eventId());
        assertEquals(1, validations.get());
    }

    @Test
    void supportsOlderWriterVersionsOnlyWhenExplicitlyRegistered() throws Exception {
        var registry = EventSchemaRegistry.builder()
                .register("SyirkahArrangementApproved", 1, "application/json", body -> assertTrue(body.length > 0))
                .register("SyirkahArrangementApproved", 2, "application/json", body -> assertTrue(body.length > 0))
                .build();

        assertDoesNotThrow(() -> registry.validate(event("SyirkahArrangementApproved", 1,
                "application/json", new byte[]{1})));
        assertDoesNotThrow(() -> registry.validate(event("SyirkahArrangementApproved", 2,
                "application/json", new byte[]{1})));
        assertThrows(EventSchemaRegistry.UnsupportedEventSchemaException.class,
                () -> registry.validate(event("SyirkahArrangementApproved", 3,
                        "application/json", new byte[]{1})));
    }

    @Test
    void rejectsUnknownEventTypeAndVersion() {
        var registry = EventSchemaRegistry.builder()
                .register("KnownEvent", 1, "application/json", body -> { })
                .build();
        assertThrows(EventSchemaRegistry.UnsupportedEventSchemaException.class,
                () -> registry.validate(event("UnknownEvent", 1, "application/json", new byte[]{1})));
        assertThrows(EventSchemaRegistry.UnsupportedEventSchemaException.class,
                () -> registry.validate(event("KnownEvent", 99, "application/json", new byte[]{1})));
    }

    @Test
    void rejectsContentTypeMismatchBeforeValidatorRuns() {
        AtomicInteger validations = new AtomicInteger();
        var registry = EventSchemaRegistry.builder()
                .register("KnownEvent", 1, "application/json", body -> validations.incrementAndGet())
                .build();
        assertThrows(EventSchemaRegistry.SchemaValidationException.class,
                () -> registry.validate(event("KnownEvent", 1, "text/plain", new byte[]{1})));
        assertEquals(0, validations.get());
    }

    @Test
    void propagatesInvalidPayloadAsSchemaFailure() {
        var registry = EventSchemaRegistry.builder()
                .register("KnownEvent", 1, "application/json",
                        body -> { throw new IllegalArgumentException("missing required field"); })
                .build();
        var failure = assertThrows(EventSchemaRegistry.SchemaValidationException.class,
                () -> registry.validate(event("KnownEvent", 1, "application/json", new byte[]{1})));
        assertTrue(failure.getMessage().contains("Payload validation failed"));
    }

    @Test
    void rejectsDuplicateSchemaRegistration() {
        var builder = EventSchemaRegistry.builder()
                .register("KnownEvent", 1, "application/json", body -> { });
        assertThrows(IllegalArgumentException.class,
                () -> builder.register("KnownEvent", 1, "application/json", body -> { }));
    }

    @Test
    void receivedEventDefensivelyCopiesBody() {
        byte[] source = new byte[]{1, 2};
        var received = event("KnownEvent", 1, "application/json", source);
        source[0] = 9;
        byte[] returned = received.body();
        returned[1] = 9;
        assertArrayEquals(new byte[]{1, 2}, received.body());
    }
}

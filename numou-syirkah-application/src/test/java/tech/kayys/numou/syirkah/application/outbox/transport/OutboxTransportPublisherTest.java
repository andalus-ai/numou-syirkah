package tech.kayys.numou.syirkah.application.outbox.transport;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import tech.kayys.numou.syirkah.application.outbox.OutboxDispatchPort;

class OutboxTransportPublisherTest {
    private OutboxDispatchPort.ClaimedEvent event() {
        return new OutboxDispatchPort.ClaimedEvent("evt-1", "tenant-1", "company-1",
                "SyirkahArrangement", "arr-1", 3, "SyirkahArrangementApproved",
                2, "{\"approved\":true}", Instant.parse("2026-01-01T00:00:00Z"),
                2, "lease-1");
    }

    @Test
    void mapsDurableMetadataAndWaitsForPublisherAcknowledgement() throws Exception {
        AtomicReference<EventEnvelope> encoded = new AtomicReference<>();
        AtomicReference<EncodedEventMessage> sent = new AtomicReference<>();
        EventCodec codec = envelope -> {
            encoded.set(envelope);
            return new EncodedEventMessage(envelope.eventId(), "application/json",
                    envelope.eventType(), envelope.schemaVersion(), envelope.payload().getBytes());
        };
        OutboxTransportPublisher adapter = new OutboxTransportPublisher(codec, message -> sent.set(message));

        adapter.publish(event());

        assertEquals("evt-1", encoded.get().eventId());
        assertEquals("tenant-1", encoded.get().tenantId());
        assertEquals("company-1", encoded.get().companyId());
        assertEquals(3, encoded.get().aggregateSequence());
        assertEquals(2, encoded.get().schemaVersion());
        assertEquals(2, encoded.get().deliveryAttempt());
        assertEquals("evt-1", sent.get().messageKey());
        assertEquals("tenant-1", sent.get().tenantId());
        assertEquals("company-1", sent.get().companyId());
        assertEquals("SyirkahArrangement", sent.get().aggregateType());
        assertEquals("arr-1", sent.get().aggregateId());
        assertEquals(3, sent.get().aggregateSequence());
        assertEquals(Instant.parse("2026-01-01T00:00:00Z"), sent.get().occurredAt());
        assertTrue(sent.get().hasCompleteEventMetadata());
    }

    @Test
    void rejectsCodecThatChangesDurableEventIdentity() {
        var adapter = new OutboxTransportPublisher(
                envelope -> new EncodedEventMessage("different-id", "application/json",
                        envelope.eventType(), envelope.schemaVersion(), new byte[]{1}),
                message -> fail("publisher must not be called"));
        assertThrows(IllegalStateException.class, () -> adapter.publish(event()));
    }

    @Test
    void rejectsCodecThatChangesEventSchema() {
        var adapter = new OutboxTransportPublisher(
                envelope -> new EncodedEventMessage(envelope.eventId(), "application/json",
                        envelope.eventType(), envelope.schemaVersion() + 1, new byte[]{1}),
                message -> fail("publisher must not be called"));
        assertThrows(IllegalStateException.class, () -> adapter.publish(event()));
    }


    @Test
    void rejectsCodecMetadataThatConflictsWithTheDurableEnvelope() {
        var adapter = new OutboxTransportPublisher(
                envelope -> new EncodedEventMessage(envelope.eventId(), "wrong-tenant", envelope.companyId(),
                        envelope.aggregateType(), envelope.aggregateId(), envelope.aggregateSequence(),
                        envelope.occurredAt(), "application/json", envelope.eventType(),
                        envelope.schemaVersion(), new byte[]{1}),
                message -> fail("publisher must not be called"));
        assertThrows(IllegalArgumentException.class, () -> adapter.publish(event()));
    }

    @Test
    void encodedMessageDefensivelyCopiesBody() {
        byte[] source = new byte[]{1, 2};
        var message = new EncodedEventMessage("evt-1", "application/json", "Example", 1, source);
        source[0] = 9;
        byte[] returned = message.body();
        returned[1] = 9;
        assertArrayEquals(new byte[]{1, 2}, message.body());
    }
}

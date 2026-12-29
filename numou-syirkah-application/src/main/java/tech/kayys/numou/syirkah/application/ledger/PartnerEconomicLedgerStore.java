package tech.kayys.numou.syirkah.application.ledger;

import tech.kayys.numou.syirkah.domain.ledger.PartnerEconomicMovement;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Locale;

/** Atomic append boundary for the Syirkah economic subledger. */
public interface PartnerEconomicLedgerStore {
    AppendReceipt append(AppendCommand command);

    record AppendCommand(
            String tenantId,
            String companyId,
            String agreementId,
            String currencyCode,
            int currencyScale,
            long expectedLastSequence,
            String idempotencyKey,
            String requestFingerprint,
            String eventId,
            Instant occurredAt,
            String correlationId,
            String causationId,
            List<PartnerEconomicMovement> movements) {
        public AppendCommand {
            tenantId = required(tenantId, "tenantId");
            companyId = required(companyId, "companyId");
            agreementId = required(agreementId, "agreementId");
            currencyCode = required(currencyCode, "currencyCode").toUpperCase(Locale.ROOT);
            if (currencyScale < 0 || currencyScale > 9) throw new IllegalArgumentException("currencyScale must be between 0 and 9");
            if (expectedLastSequence < 0) throw new IllegalArgumentException("expectedLastSequence must not be negative");
            idempotencyKey = required(idempotencyKey, "idempotencyKey");
            requestFingerprint = required(requestFingerprint, "requestFingerprint").toLowerCase(Locale.ROOT);
            if (!requestFingerprint.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("requestFingerprint must be SHA-256 hex");
            eventId = required(eventId, "eventId");
            Objects.requireNonNull(occurredAt, "occurredAt");
            movements = List.copyOf(Objects.requireNonNull(movements, "movements"));
            if (movements.isEmpty()) throw new IllegalArgumentException("at least one movement is required");
            long expected = expectedLastSequence;
            for (PartnerEconomicMovement movement : movements) {
                Objects.requireNonNull(movement, "movement");
                if (!tenantId.equals(movement.tenantId()) || !companyId.equals(movement.companyId())
                        || !agreementId.equals(movement.agreementId())) {
                    throw new IllegalArgumentException("all movements must belong to the command tenant, company and agreement");
                }
                if (!currencyCode.equalsIgnoreCase(movement.currencyCode()) || currencyScale != movement.currencyScale()) {
                    throw new IllegalArgumentException("all movements must use the command currency");
                }
                if (movement.aggregateSequence() != ++expected) {
                    throw new IllegalArgumentException("movement sequences must be contiguous after expectedLastSequence");
                }
            }
        }
        public long resultingLastSequence() {
            return movements.get(movements.size() - 1).aggregateSequence();
        }
        private static String required(String value, String name) {
            Objects.requireNonNull(value, name);
            if (value.isBlank()) throw new IllegalArgumentException(name + " must not be blank");
            return value.trim();
        }
    }

    record AppendReceipt(String eventId, long firstSequence, long lastSequence, AppendStatus status) {
        public AppendReceipt {
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(status, "status");
            if (firstSequence < 1 || lastSequence < firstSequence) throw new IllegalArgumentException("invalid sequence range");
        }
    }

    enum AppendStatus { APPENDED, ALREADY_APPENDED }
}

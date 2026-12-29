package tech.kayys.numou.syirkah.application.calculation;

import org.junit.jupiter.api.Test;
import tech.kayys.numou.syirkah.domain.calculation.CalculationSnapshot;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class ApplyCalculationSnapshotServiceTest {
    private static final Instant REQUESTED_AT = Instant.parse("2026-02-03T00:00:00Z");

    private CalculationSnapshot snapshot() {
        return CalculationSnapshot.create("tenant-1", "company-1", "calc-1", "agreement-1", 3, "close-1",
                LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"),
                Instant.parse("2026-02-01T00:00:00Z"), "algorithm", "1", "policy", "v2",
                "IDR", 0, new BigDecimal("100"), CalculationSnapshot.ResultType.PROFIT,
                CalculationSnapshot.LossClassification.NONE,
                List.of(new CalculationSnapshot.AllocationLine("party-b", new BigDecimal("60"), "nisbah", "0.6"),
                        new CalculationSnapshot.AllocationLine("party-a", new BigDecimal("40"), "nisbah", "0.4")),
                List.of("close-evidence"));
    }

    private ApplyCalculationSnapshot command(CalculationSnapshot snapshot, String key) {
        var approval = new ApplyCalculationSnapshot.Approval("approval-1",
                ApplyCalculationSnapshot.ApprovalState.APPROVED, "reviewer-1",
                Instant.parse("2026-02-02T00:00:00Z"), snapshot.contentHash(),
                snapshot.shariaPolicyId(), snapshot.shariaPolicyVersion());
        return new ApplyCalculationSnapshot("tenant-1", "company-1", "actor-1", snapshot, approval,
                key, REQUESTED_AT, "corr-1", "cause-1");
    }

    private Fixture fixture(int agreementRevision) {
        return new Fixture(agreementRevision);
    }

    @Test
    void firstApplicationWritesExactMovementsAndOutboxWithinTransaction() {
        var snapshot = snapshot();
        var fixture = fixture(3);
        var result = fixture.apply(command(snapshot, "idem-1"));

        assertInstanceOf(CalculationApplicationPort.Applied.class, result);
        assertEquals(1, fixture.work.movementWrites);
        assertEquals(List.of("party-a:40", "party-b:60"), fixture.work.allocations);
        assertEquals(1, fixture.work.applicationRecords);
        assertEquals(1, fixture.work.outboxEvents);
        assertEquals(1, fixture.work.idempotencyRecords);
        assertEquals(1, fixture.work.idempotencyLocks);
    }

    @Test
    void sameIdempotencyKeyAndSameRequestReturnsOriginalApplication() {
        var fixture = fixture(3);
        var command = command(snapshot(), "idem-1");

        var first = fixture.apply(command);
        var replay = fixture.apply(command);

        assertInstanceOf(CalculationApplicationPort.Applied.class, first);
        assertInstanceOf(CalculationApplicationPort.AlreadyApplied.class, replay);
        assertEquals(first.applicationId(), replay.applicationId());
        assertEquals(1, fixture.work.movementWrites);
        assertEquals(1, fixture.work.outboxEvents);
        assertEquals(2, fixture.work.idempotencyLocks);
    }

    @Test
    void reusingIdempotencyKeyForDifferentSnapshotReturnsConflict() {
        var fixture = fixture(3);
        var original = snapshot();
        fixture.apply(command(original, "idem-1"));
        var changed = CalculationSnapshot.create("tenant-1", "company-1", "calc-2", "agreement-1", 3, "close-1",
                LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"),
                Instant.parse("2026-02-01T00:00:00Z"), "algorithm", "1", "policy", "v2",
                "IDR", 0, new BigDecimal("100"), CalculationSnapshot.ResultType.PROFIT,
                CalculationSnapshot.LossClassification.NONE,
                List.of(new CalculationSnapshot.AllocationLine("party-a", new BigDecimal("100"), "nisbah", "1")),
                List.of("close-evidence"));

        var conflict = fixture.apply(command(changed, "idem-1"));

        assertInstanceOf(CalculationApplicationPort.Conflict.class, conflict);
        assertEquals(1, fixture.work.movementWrites);
    }

    @Test
    void staleAgreementRevisionIsRejectedBeforeAnyWrite() {
        var fixture = fixture(2);
        assertThrows(ApplyCalculationSnapshotService.ApplicationRejectedException.class,
                () -> fixture.apply(command(snapshot(), "idem-1")));
        assertEquals(0, fixture.work.movementWrites);
    }

    @Test
    void allocationToPartyOutsideLockedAgreementRevisionIsRejected() {
        var fixture = fixture(3);
        var invalid = CalculationSnapshot.create("tenant-1", "company-1", "calc-outsider", "agreement-1", 3, "close-1",
                LocalDate.parse("2026-01-01"), LocalDate.parse("2026-01-31"),
                Instant.parse("2026-02-01T00:00:00Z"), "algorithm", "1", "policy", "v2",
                "IDR", 0, new BigDecimal("100"), CalculationSnapshot.ResultType.PROFIT,
                CalculationSnapshot.LossClassification.NONE,
                List.of(new CalculationSnapshot.AllocationLine("party-outsider", new BigDecimal("100"), "nisbah", "1")),
                List.of("close-evidence"));

        assertThrows(ApplyCalculationSnapshotService.ApplicationRejectedException.class,
                () -> fixture.apply(command(invalid, "idem-outsider")));
        assertEquals(0, fixture.work.movementWrites);
        assertEquals(0, fixture.work.applicationRecords);
        assertEquals(0, fixture.work.outboxEvents);
    }

    @Test
    void mismatchedTrustedActorIsRejected() {
        var fixture = fixture(3);
        fixture.actor = "another-actor";
        assertThrows(ApplyCalculationSnapshotService.ApplicationRejectedException.class,
                () -> fixture.apply(command(snapshot(), "idem-1")));
        assertEquals(0, fixture.work.movementWrites);
    }

    private static final class Fixture {
        final FakeWork work = new FakeWork();
        final AtomicInteger ids = new AtomicInteger();
        String actor = "actor-1";
        final ApplyCalculationSnapshotService service;

        Fixture(int agreementRevision) {
            work.fixtureRevision = agreementRevision;
            service = new ApplyCalculationSnapshotService(
                    () -> new ApplyCalculationSnapshotService.ExecutionContext("tenant-1", "company-1", actor),
                    new ApplyCalculationSnapshotService.TransactionPort() {
                        @Override public <T> T inTransaction(Function<ApplyCalculationSnapshotService.Work, T> callback) {
                            return callback.apply(work);
                        }
                    },
                    () -> "application-" + ids.incrementAndGet());
        }

        CalculationApplicationPort.ApplyCalculationResult apply(ApplyCalculationSnapshot command) {
            work.currentHash = command.calculation().contentHash();
            return service.apply(command);
        }
    }

    private static final class FakeWork implements ApplyCalculationSnapshotService.Work {
        final Map<String, ApplyCalculationSnapshotService.IdempotencyRecord> idempotency = new HashMap<>();
        int fixtureRevision = 3;
        String currentHash = "";
        int idempotencyLocks;
        int movementWrites;
        int applicationRecords;
        int idempotencyRecords;
        int outboxEvents;
        List<String> allocations = List.of();

        @Override public void setTenantScope(String tenant, String company) {
            assertEquals("tenant-1", tenant);
            assertEquals("company-1", company);
        }

        @Override public void lockIdempotencyKey(String tenant, String company, String key) {
            assertEquals("tenant-1", tenant);
            assertEquals("company-1", company);
            assertFalse(key.isBlank());
            idempotencyLocks++;
        }

        @Override public ApplyCalculationSnapshotService.AgreementState findAgreementForUpdate(String agreementId) {
            assertEquals("agreement-1", agreementId);
            return new ApplyCalculationSnapshotService.AgreementState(
                    true, fixtureRevision, "policy", "v2", java.util.Set.of("party-a", "party-b"));
        }

        @Override public ApplyCalculationSnapshotService.ApprovalEvidence findApprovalForUpdate(String approvalId) {
            assertEquals("approval-1", approvalId);
            return new ApplyCalculationSnapshotService.ApprovalEvidence(
                    ApplyCalculationSnapshot.ApprovalState.APPROVED, "reviewer-1",
                    Instant.parse("2026-02-02T00:00:00Z"), currentHash,
                    "policy", "v2", true, null);
        }

        @Override public ApplyCalculationSnapshotService.IdempotencyRecord findIdempotency(
                String tenant, String company, String key) {
            return idempotency.get(tenant + "/" + company + "/" + key);
        }

        @Override public long appendPartnerMovements(String applicationId, CalculationSnapshot snapshot,
                String actorRef, Instant occurredAt) {
            movementWrites++;
            allocations = snapshot.allocations().stream()
                    .map(line -> line.partyId() + ":" + line.amount().toPlainString()).toList();
            return movementWrites;
        }

        @Override public void recordApplication(ApplyCalculationSnapshotService.ApplicationRecord record) {
            applicationRecords++;
        }

        @Override public void storeIdempotency(ApplyCalculationSnapshotService.IdempotencyRecord record) {
            idempotencyRecords++;
            idempotency.put(record.tenantId() + "/" + record.companyId() + "/" + record.key(), record);
        }

        @Override public void enqueue(ApplyCalculationSnapshotService.CalculationAppliedEvent event) {
            outboxEvents++;
        }
    }
}

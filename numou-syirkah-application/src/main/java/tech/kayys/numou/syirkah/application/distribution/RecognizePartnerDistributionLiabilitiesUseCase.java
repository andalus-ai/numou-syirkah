package tech.kayys.numou.syirkah.application.distribution;

import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Recognizes only the portion of approved profit entitlements explicitly
 * designated for distribution. Retained profit remains a separate movement.
 */
public final class RecognizePartnerDistributionLiabilitiesUseCase {
    private final ExecutionContextPort executionContext;
    private final DistributionAuthorizationPort authorization;
    private final DistributionLiabilityRecognitionStore store;

    public RecognizePartnerDistributionLiabilitiesUseCase(ExecutionContextPort executionContext,
            DistributionAuthorizationPort authorization, DistributionLiabilityRecognitionStore store) {
        this.executionContext=Objects.requireNonNull(executionContext);
        this.authorization=Objects.requireNonNull(authorization);
        this.store=Objects.requireNonNull(store);
    }

    public DistributionLiabilityRecognitionStore.RecognitionReceipt execute(Request request) {
        Objects.requireNonNull(request);
        ExecutionContext context=Objects.requireNonNull(executionContext.current(),"trusted execution context");
        authorization.assertCanRecognize(context.actorRef(),request.agreementId(),request.distributionDecisionId(),request.allocations());
        String fingerprint=fingerprint(context,request);
        String eventId="syirkah-distribution-event-"+fingerprint;
        var command=new DistributionLiabilityRecognitionStore.RecognitionCommand(
                context.tenantId(),context.companyId(),request.agreementId(),request.currencyCode(),
                request.currencyScale(),request.expectedLastSequence(),request.idempotencyKey(),fingerprint,eventId,
                request.occurredAt(),request.correlationId(),request.causationId(),request.distributionDecisionId(),
                request.approvalEvidenceReference(),request.allocations().stream()
                        .map(a -> new DistributionLiabilityRecognitionStore.EntitlementAllocation(
                                a.entitlementMovementId(),a.partyId(),a.liabilityAmount(),a.retainedAmount())).toList());
        return store.recognize(command);
    }

    private static String fingerprint(ExecutionContext c, Request r) {
        try {
            MessageDigest d=MessageDigest.getInstance("SHA-256");
            List<String> fields=new java.util.ArrayList<>(List.of("syirkah-distribution-recognition:v1",
                    c.tenantId(),c.companyId(),r.agreementId(),r.currencyCode(),Integer.toString(r.currencyScale()),
                    r.idempotencyKey(),r.distributionDecisionId(),r.approvalEvidenceReference(),
                    r.occurredAt().toString(),r.correlationId(),r.causationId()));
            r.allocations().stream().sorted(java.util.Comparator.comparing(Allocation::entitlementMovementId))
                    .forEach(a->{fields.add(a.entitlementMovementId());fields.add(a.partyId());
                        fields.add(a.liabilityAmount().toPlainString());fields.add(a.retainedAmount().toPlainString());});
            for(String f:fields){byte[] b=f.getBytes(StandardCharsets.UTF_8);d.update(ByteBuffer.allocate(4).putInt(b.length).array());d.update(b);}
            return HexFormat.of().formatHex(d.digest());
        } catch(NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }

    public record Request(String agreementId,String currencyCode,int currencyScale,long expectedLastSequence,
            String idempotencyKey,Instant occurredAt,String correlationId,String causationId,
            String distributionDecisionId,String approvalEvidenceReference,List<Allocation> allocations) {
        public Request {
            agreementId=required(agreementId,"agreementId"); currencyCode=required(currencyCode,"currencyCode").toUpperCase(java.util.Locale.ROOT);
            if(!currencyCode.matches("[A-Z]{3}")||currencyScale<0||currencyScale>9||expectedLastSequence<0) throw new IllegalArgumentException("invalid currency or sequence");
            idempotencyKey=required(idempotencyKey,"idempotencyKey"); Objects.requireNonNull(occurredAt);
            correlationId=required(correlationId,"correlationId"); causationId=required(causationId,"causationId");
            distributionDecisionId=required(distributionDecisionId,"distributionDecisionId");
            approvalEvidenceReference=required(approvalEvidenceReference,"approvalEvidenceReference");
            allocations=Objects.requireNonNull(allocations).stream().map(a -> new Allocation(
                    a.entitlementMovementId(), a.partyId(),
                    exactScale(a.liabilityAmount(), currencyScale), exactScale(a.retainedAmount(), currencyScale))).toList();
            if(allocations.isEmpty()) throw new IllegalArgumentException("allocations must not be empty");
            if(allocations.stream().map(Allocation::entitlementMovementId).distinct().count()!=allocations.size())
                throw new IllegalArgumentException("an entitlement may appear only once per recognition command");
        }
    }
    public record Allocation(String entitlementMovementId,String partyId,BigDecimal liabilityAmount,BigDecimal retainedAmount) {
        public Allocation {
            entitlementMovementId=required(entitlementMovementId,"entitlementMovementId"); partyId=required(partyId,"partyId");
            Objects.requireNonNull(liabilityAmount); Objects.requireNonNull(retainedAmount);
            if(liabilityAmount.signum()<0||retainedAmount.signum()<0||liabilityAmount.add(retainedAmount).signum()<=0)
                throw new IllegalArgumentException("liability and retained amounts must be non-negative and not both zero");
        }
    }
    public record ExecutionContext(String tenantId,String companyId,String actorRef) {
        public ExecutionContext {tenantId=required(tenantId,"tenantId");companyId=required(companyId,"companyId");actorRef=required(actorRef,"actorRef");}
    }
    @FunctionalInterface public interface ExecutionContextPort {ExecutionContext current();}
    @FunctionalInterface public interface DistributionAuthorizationPort {
        void assertCanRecognize(String actorRef,String agreementId,String distributionDecisionId,List<Allocation> allocations);
    }
    private static BigDecimal exactScale(BigDecimal v,int scale) {
        Objects.requireNonNull(v,"allocation amount");
        try { return v.setScale(scale, java.math.RoundingMode.UNNECESSARY); }
        catch (ArithmeticException e) { throw new IllegalArgumentException("allocation exceeds currency precision",e); }
    }
    private static String required(String v,String n){Objects.requireNonNull(v,n);if(v.isBlank())throw new IllegalArgumentException(n+" must not be blank");return v.trim();}
}

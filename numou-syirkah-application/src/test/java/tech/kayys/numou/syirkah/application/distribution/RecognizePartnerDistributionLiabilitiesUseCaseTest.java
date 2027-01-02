package tech.kayys.numou.syirkah.application.distribution;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
class RecognizePartnerDistributionLiabilitiesUseCaseTest {
 @Test void derivesStableFingerprintAndAuthorizesBeforeStore(){
  AtomicInteger authorized=new AtomicInteger(),stored=new AtomicInteger();
  final DistributionLiabilityRecognitionStore.RecognitionCommand[] captured=new DistributionLiabilityRecognitionStore.RecognitionCommand[1];
  var uc=new RecognizePartnerDistributionLiabilitiesUseCase(
   ()->new RecognizePartnerDistributionLiabilitiesUseCase.ExecutionContext("tenant","company","actor"),
   (actor,agreement,decision,allocations)->{assertEquals("actor",actor);assertEquals("agreement",agreement);assertEquals("decision-1",decision);authorized.incrementAndGet();},
   command->{captured[0]=command;stored.incrementAndGet();return new DistributionLiabilityRecognitionStore.RecognitionReceipt(command.eventId(),4,5,1,1,false);});
  var request=new RecognizePartnerDistributionLiabilitiesUseCase.Request("agreement","IDR",2,3,"recognize-1",
   Instant.parse("2027-01-01T00:00:00Z"),"corr","cause","decision-1","governance://decision-1",
   List.of(new RecognizePartnerDistributionLiabilitiesUseCase.Allocation("entitlement-1","party-1",new BigDecimal("60.00"),new BigDecimal("20.00"))));
  var result=uc.execute(request);
  assertEquals(1,authorized.get());assertEquals(1,stored.get());assertEquals(1,result.recognizedEntitlements());assertEquals(1,result.retainedEntitlements());
  assertEquals(64,captured[0].requestFingerprint().length());assertTrue(captured[0].eventId().endsWith(captured[0].requestFingerprint()));
 }
 @Test void rejectsNegativeOrEmptyAllocation(){
  assertThrows(IllegalArgumentException.class,()->new RecognizePartnerDistributionLiabilitiesUseCase.Allocation("e","p",new BigDecimal("-1"),BigDecimal.ZERO));
  assertThrows(IllegalArgumentException.class,()->new RecognizePartnerDistributionLiabilitiesUseCase.Allocation("e","p",BigDecimal.ZERO,BigDecimal.ZERO));
 }
 @Test void rejectsDuplicateSourceEntitlementsInOneCommand(){
  var a=new RecognizePartnerDistributionLiabilitiesUseCase.Allocation("e","p",BigDecimal.ONE,BigDecimal.ZERO);
  assertThrows(IllegalArgumentException.class,()->new RecognizePartnerDistributionLiabilitiesUseCase.Request("a","IDR",0,0,"key",Instant.now(),"c","x","decision","evidence",List.of(a,a)));
 }
}

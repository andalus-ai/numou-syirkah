package tech.kayys.numou.syirkah.domain.ledger;
import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
class DistributionAvailabilityTest {
 private static final Instant NOW=Instant.parse("2027-01-01T00:00:00Z");
 @Test void computesUnallocatedEntitlementAfterPartialLiabilityAndRetention(){
  var l=new PartnerEconomicLedger("t","c","a","IDR",0,List.of(
   m("profit",PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT,null,"100",1,"calc"),
   m("payable",PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION,null,"60",2,"distribution-entitlement:profit"),
   m("retained",PartnerEconomicMovement.MovementType.RETAINED_PROFIT_ALLOCATION,null,"20",3,"distribution-entitlement:profit")));
  assertEquals(new BigDecimal("20"),l.availableForDistribution("profit"));
 }
 @Test void reversalsOfDistributionRestoreAvailability(){
  var l=new PartnerEconomicLedger("t","c","a","IDR",0,List.of(
   m("profit",PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT,null,"100",1,"calc"),
   m("payable",PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION,null,"60",2,"distribution-entitlement:profit"),
   m("reverse-payable",PartnerEconomicMovement.MovementType.REVERSAL,"payable","10",3,"correction")));
  assertEquals(new BigDecimal("50"),l.availableForDistribution("profit"));
 }
 @Test void refusesReversingEntitlementBelowRecognizedAmount(){
  var l=new PartnerEconomicLedger("t","c","a","IDR",0,List.of(
   m("profit",PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT,null,"100",1,"calc"),
   m("payable",PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION,null,"60",2,"distribution-entitlement:profit")));
  assertThrows(IllegalArgumentException.class,()->l.append(m("reverse-profit",PartnerEconomicMovement.MovementType.REVERSAL,"profit","50",3,"correction")));
 }
 @Test void refusesOverAllocationOfOneEntitlement(){
  var l=new PartnerEconomicLedger("t","c","a","IDR",0,List.of(
   m("profit",PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT,null,"100",1,"calc"),
   m("payable",PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION,null,"80",2,"distribution-entitlement:profit")));
  assertThrows(IllegalArgumentException.class,()->l.append(m("retained",PartnerEconomicMovement.MovementType.RETAINED_PROFIT_ALLOCATION,null,"21",3,"distribution-entitlement:profit")));
  assertEquals(new BigDecimal("20"),l.availableForDistribution("profit"));
 }
 private static PartnerEconomicMovement m(String id,PartnerEconomicMovement.MovementType type,String reversal,String amount,long seq,String source){
  return new PartnerEconomicMovement(id,"t","c","a",1,"p",type,reversal,new BigDecimal(amount),"IDR",0,source,"a".repeat(64),"evidence",seq,NOW);
 }
}

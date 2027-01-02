package tech.kayys.numou.syirkah.persistence.jdbc;

import tech.kayys.numou.syirkah.application.distribution.DistributionLiabilityRecognitionStore;
import tech.kayys.numou.syirkah.application.ledger.PartnerEconomicLedgerStore;
import tech.kayys.numou.syirkah.domain.ledger.PartnerEconomicLedger;
import tech.kayys.numou.syirkah.domain.ledger.PartnerEconomicMovement;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/**
 * Atomically verifies distribution approval, source entitlements and remaining
 * distributable amounts before appending liability/retention movements.
 */
public final class JdbcDistributionLiabilityRecognitionStore implements DistributionLiabilityRecognitionStore {
    private final DataSource dataSource;
    private final JdbcPartnerEconomicLedgerStore ledgerStore;
    private final DistributionApprovalGate approvalGate;

    public JdbcDistributionLiabilityRecognitionStore(DataSource dataSource, DistributionApprovalGate approvalGate) {
        this.dataSource=Objects.requireNonNull(dataSource,"dataSource");
        this.ledgerStore=new JdbcPartnerEconomicLedgerStore(dataSource);
        this.approvalGate=Objects.requireNonNull(approvalGate,"approvalGate");
    }

    @Override
    public RecognitionReceipt recognize(RecognitionCommand command) {
        Objects.requireNonNull(command,"command");
        try(Connection connection=dataSource.getConnection()) {
            boolean previous=connection.getAutoCommit();
            try {
                connection.setAutoCommit(false);
                setScope(connection,command.tenantId(),command.companyId());
                lock(connection,"agreement",command.tenantId(),command.companyId(),command.agreementId());
                lock(connection,"idempotency",command.tenantId(),command.companyId(),command.idempotencyKey());

                RecognitionReceipt replay=findExisting(connection,command);
                if(replay!=null){connection.commit();return replay;}

                approvalGate.assertApproved(connection,command);
                List<PartnerEconomicMovement> history=loadHistory(connection,command);
                PartnerEconomicLedger ledger=new PartnerEconomicLedger(command.tenantId(),command.companyId(),
                        command.agreementId(),command.currencyCode(),command.currencyScale(),history);
                if(ledger.lastSequence()!=command.expectedLastSequence()) {
                    throw new JdbcPartnerEconomicLedgerStore.OptimisticConcurrencyException(
                            "agreement sequence changed; expected "+command.expectedLastSequence()+" but found "+ledger.lastSequence());
                }

                List<PartnerEconomicMovement> movements=new ArrayList<>();
                long sequence=command.expectedLastSequence();
                int recognized=0,retained=0;
                for(EntitlementAllocation allocation:command.allocations()) {
                    PartnerEconomicMovement source=history.stream()
                            .filter(m->m.movementId().equals(allocation.entitlementMovementId())).findFirst()
                            .orElseThrow(()->new RecognitionConflictException("source profit entitlement does not exist"));
                    if(source.type()!=PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT
                            ||!source.partyId().equals(allocation.partyId())
                            ||!source.agreementId().equals(command.agreementId())
                            ||!source.currencyCode().equalsIgnoreCase(command.currencyCode())
                            ||source.currencyScale()!=command.currencyScale()) {
                        throw new RecognitionConflictException("distribution allocation does not match its source entitlement");
                    }
                    BigDecimal liability=exact(allocation.liabilityAmount(),command.currencyScale());
                    BigDecimal retainedAmount=exact(allocation.retainedAmount(),command.currencyScale());
                    BigDecimal total=liability.add(retainedAmount);
                    if(total.signum()<=0||total.compareTo(ledger.availableForDistribution(source.movementId()))>0) {
                        throw new RecognitionConflictException("distribution plus retention exceeds the unallocated source entitlement");
                    }
                    String sourceRef="distribution-entitlement:"+source.movementId();
                    String evidence=command.approvalEvidenceReference();
                    if(liability.signum()>0) {
                        movements.add(movement(command,source,PartnerEconomicMovement.MovementType.DISTRIBUTION_LIABILITY_RECOGNITION,
                                liability,sourceRef,evidence,++sequence, "LIABILITY"));
                        recognized++;
                    }
                    if(retainedAmount.signum()>0) {
                        movements.add(movement(command,source,PartnerEconomicMovement.MovementType.RETAINED_PROFIT_ALLOCATION,
                                retainedAmount,sourceRef,evidence,++sequence, "RETAINED"));
                        retained++;
                    }
                }
                PartnerEconomicLedgerStore.AppendCommand append=new PartnerEconomicLedgerStore.AppendCommand(
                        command.tenantId(),command.companyId(),command.agreementId(),command.currencyCode(),
                        command.currencyScale(),command.expectedLastSequence(),command.idempotencyKey(),
                        command.requestFingerprint(),command.eventId(),command.occurredAt(),
                        command.correlationId(),command.causationId(),movements);
                PartnerEconomicLedgerStore.AppendReceipt receipt=ledgerStore.appendWithinTransaction(connection,append);
                connection.commit();
                return new RecognitionReceipt(receipt.eventId(),receipt.firstSequence(),receipt.lastSequence(),
                        recognized,retained,receipt.status()==PartnerEconomicLedgerStore.AppendStatus.ALREADY_APPENDED);
            } catch(RuntimeException|SQLException|Error failure) {
                try{connection.rollback();}catch(SQLException rollback){failure.addSuppressed(rollback);}
                if(failure instanceof RuntimeException e)throw e;
                if(failure instanceof Error e)throw e;
                throw new JdbcPartnerEconomicLedgerStore.PersistenceException("Unable to recognize distribution liabilities",failure);
            } finally {try{connection.setAutoCommit(previous);}catch(SQLException ignored){}}
        } catch(SQLException failure) {
            throw new JdbcPartnerEconomicLedgerStore.PersistenceException("Unable to acquire distribution recognition connection",failure);
        }
    }

    private static PartnerEconomicMovement movement(RecognitionCommand c,PartnerEconomicMovement source,
            PartnerEconomicMovement.MovementType type,BigDecimal amount,String sourceRef,String evidence,long sequence,String suffix) {
        String id="syirkah-distribution-movement-"+digest(c.requestFingerprint(),source.movementId(),suffix);
        return new PartnerEconomicMovement(id,c.tenantId(),c.companyId(),c.agreementId(),source.agreementRevision(),
                source.partyId(),type,null,amount,c.currencyCode(),c.currencyScale(),sourceRef,
                source.sourceContentHash(),evidence,sequence,c.occurredAt());
    }

    private static List<PartnerEconomicMovement> loadHistory(Connection c,RecognitionCommand command)throws SQLException{
        String sql="""
                SELECT movement_id,tenant_id,company_id,agreement_id,agreement_revision,party_id,movement_type,
                       reversal_of_movement_id,amount,currency_code,currency_scale,source_reference,
                       source_content_hash,evidence_reference,aggregate_sequence,occurred_at
                FROM syirkah_economic_movement
                WHERE tenant_id=? AND company_id=? AND agreement_id=? ORDER BY aggregate_sequence
                """;
        List<PartnerEconomicMovement> history=new ArrayList<>();
        try(PreparedStatement s=c.prepareStatement(sql)){
            s.setString(1,command.tenantId());s.setString(2,command.companyId());s.setString(3,command.agreementId());
            try(ResultSet r=s.executeQuery()){while(r.next())history.add(new PartnerEconomicMovement(
                    r.getString(1),r.getString(2),r.getString(3),r.getString(4),r.getInt(5),r.getString(6),
                    PartnerEconomicMovement.MovementType.valueOf(r.getString(7)),r.getString(8),r.getBigDecimal(9),
                    r.getString(10),r.getInt(11),r.getString(12),r.getString(13),r.getString(14),r.getLong(15),
                    r.getTimestamp(16).toInstant()));}
        }
        return history;
    }

    private static RecognitionReceipt findExisting(Connection c,RecognitionCommand command)throws SQLException{
        try(PreparedStatement s=c.prepareStatement("""
                SELECT request_fingerprint,event_id,first_sequence,last_sequence
                FROM syirkah_economic_command WHERE tenant_id=? AND company_id=? AND idempotency_key=?
                """)){
            s.setString(1,command.tenantId());s.setString(2,command.companyId());s.setString(3,command.idempotencyKey());
            try(ResultSet r=s.executeQuery()){
                if(!r.next())return null;
                if(!command.requestFingerprint().equals(r.getString(1)) || !command.eventId().equals(r.getString(2)))
                    throw new JdbcPartnerEconomicLedgerStore.IdempotencyConflictException("distribution idempotency key was reused with different content");
                int recognized=(int)command.allocations().stream().filter(a->a.liabilityAmount().signum()>0).count();
                int retained=(int)command.allocations().stream().filter(a->a.retainedAmount().signum()>0).count();
                return new RecognitionReceipt(r.getString(2),r.getLong(3),r.getLong(4),recognized,retained,true);
            }
        }
    }

    private static BigDecimal exact(BigDecimal value,int scale){
        Objects.requireNonNull(value,"allocation amount");
        if(value.signum()<0) throw new RecognitionConflictException("allocation amounts must not be negative");
        try{return value.setScale(scale,RoundingMode.UNNECESSARY);}
        catch(ArithmeticException e){throw new RecognitionConflictException("allocation exceeds currency precision");}
    }
    private static void setScope(Connection c,String tenant,String company)throws SQLException{
        try(PreparedStatement s=c.prepareStatement("SELECT set_config('app.tenant_id', ?, true), set_config('app.company_id', ?, true)")){
            s.setString(1,tenant);s.setString(2,company);s.execute();
        }
    }
    private static void lock(Connection c,String kind,String tenant,String company,String key)throws SQLException{
        String lock=kind+"|"+tenant.length()+":"+tenant+"|"+company.length()+":"+company+"|"+key.length()+":"+key;
        try(PreparedStatement s=c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")){s.setString(1,lock);s.execute();}
    }
    private static String digest(String...fields){
        try{MessageDigest d=MessageDigest.getInstance("SHA-256");for(String f:fields){byte[] b=f.getBytes(StandardCharsets.UTF_8);d.update(java.nio.ByteBuffer.allocate(4).putInt(b.length).array());d.update(b);}return HexFormat.of().formatHex(d.digest());}
        catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    public static final class RecognitionConflictException extends RuntimeException{public RecognitionConflictException(String m){super(m);}}
}

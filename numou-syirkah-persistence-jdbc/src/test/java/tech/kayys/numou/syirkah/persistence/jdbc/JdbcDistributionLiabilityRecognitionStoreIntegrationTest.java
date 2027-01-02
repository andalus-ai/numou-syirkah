package tech.kayys.numou.syirkah.persistence.jdbc;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tech.kayys.numou.syirkah.application.distribution.DistributionLiabilityRecognitionStore;
import tech.kayys.numou.syirkah.application.ledger.PartnerEconomicLedgerStore;
import tech.kayys.numou.syirkah.domain.ledger.PartnerEconomicMovement;

import javax.sql.DataSource;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

@Testcontainers(disabledWithoutDocker = true)
class JdbcDistributionLiabilityRecognitionStoreIntegrationTest {
    private static final String TENANT="distribution-tenant";
    private static final String COMPANY="distribution-company";
    private static final String AGREEMENT="distribution-agreement";
    private static final Instant NOW=Instant.parse("2027-01-01T10:00:00Z");
    @Container private static final PostgreSQLContainer<?> POSTGRES=new PostgreSQLContainer<>("postgres:16-alpine");
    private static DataSource admin,application;

    @BeforeAll static void migrate() throws Exception {
        PGSimpleDataSource a=new PGSimpleDataSource();a.setURL(POSTGRES.getJdbcUrl());a.setUser(POSTGRES.getUsername());a.setPassword(POSTGRES.getPassword());admin=a;
        for(String name:List.of("V001__syirkah_application.sql","V002__syirkah_agreement_sequence.sql",
                "V003__syirkah_outbox_delivery.sql","V004__partner_economic_ledger.sql",
                "V005__governance_approval_evidence.sql","V006__calculation_snapshot_store.sql")) {
            try(InputStream in=JdbcDistributionLiabilityRecognitionStoreIntegrationTest.class.getResourceAsStream("/db/migration/"+name)) {
                if(in==null)throw new IllegalStateException("Missing migration "+name);
                try(Connection c=admin.getConnection();Statement s=c.createStatement()){s.execute(new String(in.readAllBytes(),StandardCharsets.UTF_8));}
            }
        }
        try(Connection c=admin.getConnection();Statement s=c.createStatement()) {
            s.execute("CREATE ROLE syirkah_distribution_app LOGIN PASSWORD 'syirkah_distribution_app' NOSUPERUSER NOBYPASSRLS");
            s.execute("GRANT USAGE ON SCHEMA public TO syirkah_distribution_app");
            s.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO syirkah_distribution_app");
        }
        PGSimpleDataSource app=new PGSimpleDataSource();app.setURL(POSTGRES.getJdbcUrl());app.setUser("syirkah_distribution_app");app.setPassword("syirkah_distribution_app");application=app;
    }

    @BeforeEach void clean() throws Exception {
        try(Connection c=admin.getConnection();Statement s=c.createStatement()) {
            s.executeUpdate("DELETE FROM syirkah_outbox WHERE tenant_id='"+TENANT+"'");
            s.executeUpdate("DELETE FROM syirkah_economic_command WHERE tenant_id='"+TENANT+"'");
            s.executeUpdate("DELETE FROM syirkah_economic_movement WHERE tenant_id='"+TENANT+"'");
            s.executeUpdate("DELETE FROM syirkah_economic_ledger_sequence WHERE tenant_id='"+TENANT+"'");
        }
        seedEntitlement();
    }

    @Test void recognizesLiabilityAndRetentionAtomicallyAgainstOneEntitlement() {
        AtomicInteger approvalChecks=new AtomicInteger();
        var store=new JdbcDistributionLiabilityRecognitionStore(application,(connection,command)->{
            assertFalse(connection.getAutoCommit());assertEquals("distribution-decision-1",command.distributionDecisionId());approvalChecks.incrementAndGet();
        });
        var receipt=store.recognize(command("recognize-1","d".repeat(64),"distribution-event-1",1,"60.00","20.00"));
        assertFalse(receipt.replayed());assertEquals(2,receipt.recognizedEntitlements()+receipt.retainedEntitlements());
        assertEquals(3,receipt.lastSequence());assertEquals(1,approvalChecks.get());
        assertEquals(1,count("SELECT count(*) FROM syirkah_economic_movement WHERE movement_type='PROFIT_ENTITLEMENT'"));
        assertEquals(1,count("SELECT count(*) FROM syirkah_economic_movement WHERE movement_type='DISTRIBUTION_LIABILITY_RECOGNITION' AND amount=60.00"));
        assertEquals(1,count("SELECT count(*) FROM syirkah_economic_movement WHERE movement_type='RETAINED_PROFIT_ALLOCATION' AND amount=20.00"));
        assertEquals(2,count("SELECT count(*) FROM syirkah_outbox"));
    }

    @Test void rejectsOverAllocationAndRollsBackEveryWrite() {
        var store=new JdbcDistributionLiabilityRecognitionStore(application,(connection,command)->{});
        assertThrows(JdbcDistributionLiabilityRecognitionStore.RecognitionConflictException.class,
                ()->store.recognize(command("too-much","e".repeat(64),"distribution-event-2",1,"80.00","30.00")));
        assertEquals(1,count("SELECT count(*) FROM syirkah_economic_movement"));
        assertEquals(1,count("SELECT count(*) FROM syirkah_outbox"));
        assertEquals(1,count("SELECT last_sequence FROM syirkah_economic_ledger_sequence"));
    }

    @Test void committedCommandReplayDoesNotDependOnApprovalRemainingCurrent() {
        var original=new JdbcDistributionLiabilityRecognitionStore(application,(connection,command)->{});
        var command=command("recognize-replay","f".repeat(64),"distribution-event-replay",1,"60.00","20.00");
        var first=original.recognize(command);
        AtomicInteger revokedGateCalls=new AtomicInteger();
        var retry=new JdbcDistributionLiabilityRecognitionStore(application,(connection,ignored)->{
            revokedGateCalls.incrementAndGet();throw new IllegalStateException("approval is now superseded");
        });
        var replay=retry.recognize(command);
        assertTrue(replay.replayed());assertEquals(first.eventId(),replay.eventId());assertEquals(0,revokedGateCalls.get());
        assertEquals(3,count("SELECT count(*) FROM syirkah_economic_movement"));
    }

    private static void seedEntitlement() {
        var movement=new PartnerEconomicMovement("profit-entitlement-1",TENANT,COMPANY,AGREEMENT,4,"partner-1",
                PartnerEconomicMovement.MovementType.PROFIT_ENTITLEMENT,null,new BigDecimal("100.00"),"IDR",2,
                "calculation:calc-1:approval:approval-1","a".repeat(64),"snapshot://calc-1",1,NOW);
        var command=new PartnerEconomicLedgerStore.AppendCommand(TENANT,COMPANY,AGREEMENT,"IDR",2,0,
                "seed-entitlement","b".repeat(64),"seed-event",NOW,"seed-correlation","seed-causation",List.of(movement));
        new JdbcPartnerEconomicLedgerStore(application).append(command);
    }

    private static DistributionLiabilityRecognitionStore.RecognitionCommand command(String key,String fingerprint,
            String event,long expected,String liability,String retained) {
        return new DistributionLiabilityRecognitionStore.RecognitionCommand(TENANT,COMPANY,AGREEMENT,"IDR",2,
                expected,key,fingerprint,event,NOW.plusSeconds(60),"distribution-correlation","seed-event",
                "distribution-decision-1","governance://distribution-decision-1",
                List.of(new DistributionLiabilityRecognitionStore.EntitlementAllocation("profit-entitlement-1","partner-1",
                        new BigDecimal(liability),new BigDecimal(retained))));
    }

    private static long count(String sql) {
        try(Connection c=admin.getConnection();Statement s=c.createStatement();var r=s.executeQuery(sql)){r.next();return r.getLong(1);}
        catch(Exception e){throw new IllegalStateException(e);}
    }
}

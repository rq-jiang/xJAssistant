package com.acme.support.diagnostics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

// Explicitly invoked in the isolated REL-05 project, never via ordinary mvn test.
class DiagnosticStoreIT {
    @Test
    void exerciseStore() throws Exception {
        String url=System.getenv("REL05_URL");
        assertTrue(url!=null && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/verify"));
        var source=new DriverManagerDataSource(url,"verify",System.getenv("REL05_PASSWORD"));
        var db=new JdbcTemplate(source);
        assertEquals(System.getenv("REL05_PROJECT"),db.queryForObject("select run from verification_scope",String.class));
        var tx=new TransactionTemplate(new DataSourceTransactionManager(source));
        var diagnostics=new Diagnostics(db,new SimpleMeterRegistry(),true,8);
        var monitor=new AlertMonitor(db,diagnostics);
        var tenant=UUID.randomUUID();
        var ctx=new Diagnostics.Context(tenant,null,null,null,null,null,null);
        try {
            tx.executeWithoutResult(status -> {
                diagnostics.record(ctx,"API","TEST","ERROR","INTERNAL_ERROR",false);
                status.setRollbackOnly();
            });
        } finally { diagnostics.stop(); }
        assertEquals(1,db.queryForObject("select count(*) from diagnostic_event where tenant_id=?",Integer.class,tenant));
        var end=Instant.parse("2030-01-01T12:05:00Z");
        tx.executeWithoutResult(status -> {
            db.update("delete from diagnostic_event where tenant_id=?",tenant);
            for (int i=0;i<4;i++) add(db,tenant,end.minusSeconds(300));
            add(db,tenant,end.minusSeconds(301));
            add(db,tenant,end);
            monitor.evaluate(end,true);
            assertEquals(0,active(db,tenant));
            add(db,tenant,end.minusSeconds(1));
            monitor.evaluate(end,true);
            monitor.evaluate(end,true);
            assertEquals(1,active(db,tenant));
            assertEquals(5,db.queryForObject("select window_count from diagnostic_alert where tenant_id=?",Integer.class,tenant));
            monitor.evaluate(end.plusSeconds(360),false);
            assertEquals(1,active(db,tenant));
            monitor.evaluate(end.plusSeconds(420),true);
            assertEquals(0,active(db,tenant));
            for (int i=0;i<5;i++) add(db,tenant,end.plusSeconds(420));
            monitor.evaluate(end.plusSeconds(480),true);
            assertEquals(1,active(db,tenant));
            assertEquals(2,db.queryForObject("select count(*) from diagnostic_alert where tenant_id=?",Integer.class,tenant));
            add(db,tenant,Instant.now().minusSeconds(31*86400));
            monitor.purge();
            assertEquals(12,db.queryForObject("select count(*) from diagnostic_event where tenant_id=?",Integer.class,tenant));
            status.setRollbackOnly();
        });
    }

    private int active(JdbcTemplate db,UUID tenant) {
        return db.queryForObject("select count(*) from diagnostic_alert where status='ACTIVE' and tenant_id=?",Integer.class,tenant);
    }

    private void add(JdbcTemplate db,UUID tenant,Instant at) {
        db.update("""
            insert into diagnostic_event(occurrence_id,tenant_id,occurred_at,source,stage,level,code,retryable,summary)
            values(gen_random_uuid(),?,?,'TEST','TEST','ERROR','TEST',false,'测试')
            """,tenant,Timestamp.from(at));
    }
}

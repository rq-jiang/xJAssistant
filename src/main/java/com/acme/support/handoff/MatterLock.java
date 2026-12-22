package com.acme.support.handoff;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

@Component
public final class MatterLock {
    static final String ACTIVE="state in ('SENDING','UNKNOWN','ACCEPTED','TAKEN')";
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final MeterRegistry metrics;

    public MatterLock(JdbcTemplate db,PlatformTransactionManager manager,MeterRegistry metrics){
        this.db=db;
        this.tx=new TransactionTemplate(manager);
        this.metrics=metrics;
    }

    <T> T locked(String owner,String key, Function<UUID,T> body){
        return tx.execute(status->{
            UUID id=db.queryForObject("""
                    insert into handoff_scope values (?,?,?)
                    on conflict(owner,scope_key) do update set scope_key=excluded.scope_key returning id
                    """,UUID.class,UUID.randomUUID(),owner,key);
            return body.apply(id);
        });
    }

    public static class Protected extends RuntimeException {}
    public <T> T aftercare(String owner,UUID line,Supplier<T> write){
        return locked(owner,"line/"+line,id->{
            if(Boolean.TRUE.equals(db.queryForObject(
                    "select exists(select 1 from handoff_request where scope_id=? and "+ACTIVE+")",Boolean.class,id))){
                metrics.counter("handoff.blocked_write").increment();
                throw new Protected();
            }
            return write.get();
        });
    }
}

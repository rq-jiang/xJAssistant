package com.acme.support.diagnostics;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(name="diagnostics.enabled",matchIfMissing=true)
public class AlertMonitor {
    private final JdbcTemplate db;
    private final Diagnostics diagnostics;
    public AlertMonitor(JdbcTemplate db,Diagnostics diagnostics) {
        this.db=db;
        this.diagnostics=diagnostics;
    }

    @Scheduled(cron="0 * * * * *",zone="UTC")
    @Transactional
    public void tick() {
        evaluate(Instant.now(),diagnostics.healthy());
    }

    void evaluate(Instant clock,boolean healthy) {
        Instant end=clock.truncatedTo(ChronoUnit.MINUTES);
        Timestamp to=Timestamp.from(end), from=Timestamp.from(end.minusSeconds(300));
        if (!Boolean.TRUE.equals(db.queryForObject("select pg_try_advisory_xact_lock(110506)",Boolean.class))) return;
        db.update("""
                insert into diagnostic_alert(id,tenant_id,source,code,status,window_count,opened_at,updated_at)
                select gen_random_uuid(),tenant_id,source,code,'ACTIVE',count(*),?,?
                from diagnostic_event where level='ERROR' and occurred_at>=? and occurred_at<?
                group by tenant_id,source,code having count(*)>=5
                on conflict (tenant_id,source,code) where status='ACTIVE'
                do update set window_count=excluded.window_count,updated_at=excluded.updated_at
                """,to,to,from,to);
        if (healthy) db.update("""
                update diagnostic_alert a set status='RESOLVED',updated_at=?,resolved_at=?,
                  window_count=(select count(*) from diagnostic_event e where e.tenant_id=a.tenant_id
                    and e.source=a.source and e.code=a.code and e.level='ERROR' and occurred_at>=? and occurred_at<?)
                where a.status='ACTIVE' and a.updated_at<? and not exists
                  (select 1 from diagnostic_coverage where (state<>'RUNNING' or started_at<now()-interval '60 seconds') and started_at<? and (ended_at is null or ended_at>?))
                """,to,to,from,to,to,to,from);
    }

    @Scheduled(cron="0 0 2 * * *",zone="UTC")
    public void purge() {
        purge("diagnostic_event","occurrence_id","occurred_at");
        purge("diagnostic_alert","id","resolved_at");
        purge("diagnostic_coverage","id","ended_at");
    }

    private void purge(String table,String id,String time) {
        String sql="delete from "+table+" where "+id+" in (select "+id+" from "+table+
                " where "+time+" < now()-interval '30 days' order by "+time+" limit 1000)";
        while (db.update(sql)==1000) {
            if (Thread.currentThread().isInterrupted()) break;
        }
    }
}

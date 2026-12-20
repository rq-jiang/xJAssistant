package com.acme.support.diagnostics;

import com.acme.support.application.Failure;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicLong;

@Component
public class Diagnostics {
    private final JdbcTemplate db;
    private final ThreadPoolExecutor writer;
    private final Counter dropped;
    private final boolean enabled;
    private UUID instance = UUID.randomUUID();
    private final Instant started = Instant.now();
    private final AtomicLong missed = new AtomicLong();
    private volatile Instant checked;
    private volatile Instant gap;
    private final AtomicLong lastWarning = new AtomicLong();

    public Diagnostics(JdbcTemplate db, MeterRegistry metrics,
                       @Value("${diagnostics.enabled:true}") boolean enabled,
                       @Value("${diagnostics.capacity:1024}") int capacity) {
        this.db=db;
        this.enabled=enabled;
        dropped=metrics.counter("diagnostics.dropped");
        writer=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,new ArrayBlockingQueue<>(capacity),
                Thread.ofPlatform().daemon().name("diagnostic-writer").factory());
    }

    @org.springframework.beans.factory.annotation.Value("${diagnostics.instance:backend}")
    void instanceName(String name) {
        instance=UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }

    public record Context(UUID tenant, UUID user, String trace, UUID session, UUID job, UUID event, Integer attempt) {
        public static Context request(UUID tenant, UUID user, UUID session) {
            return new Context(tenant,user,MDC.get("traceId"),session,null,null,null);
        }
    }

    public void failure(Context ctx, String source, Failure failure) {
        String code=failure.code();
        String stage=code.startsWith("GENERATION_") ? "GENERATION" :
                code.startsWith("EMBEDDING_") ? "EMBEDDING" : source;
        record(ctx,source,stage,failure.status()>=500 ? "ERROR":"INFO",code,failure.retryable());
    }

    // Only internal constants and typed identifiers enter the diagnostic output.
    public static String summary(String code) {
        return switch (code) {
            case "GENERATION_TIMEOUT" -> "生成服务超时";
            case "EMBEDDING_TIMEOUT" -> "向量服务超时";
            case "GENERATION_INVALID_RESPONSE" -> "生成响应不完整";
            case "DATABASE_ERROR" -> "数据服务异常";
            case "OUTBOX_FAILED" -> "消息投递未确认";
            case "LEASE_EXPIRED" -> "任务租约到期";
            case "PARSE_FAILED" -> "原件解析失败";
            case "CACHE_BYPASS" -> "缓存不可用，本次已绕过";
            case "CHAT_CANCELLED" -> "生成已取消或连接已断开";
            case "FAILURE_MARK_FAILED" -> "消息失败状态写入失败";
            case "RECOVERED" -> "重试后已恢复";
            case "FORBIDDEN" -> "访问被拒绝";
            default -> "请根据错误码和追踪编号核查";
        };
    }

    public void record(Context ctx,String source,String stage,String level,String code,boolean retryable) {
        if (!enabled) return;
        UUID id=UUID.randomUUID();
        Instant at=Instant.now();
        String trace=ctx.trace()!=null && ctx.trace().matches("[a-fA-F0-9]{32}") ? ctx.trace():null;
        LoggerFactory.getLogger("diagnostics").atLevel(org.slf4j.event.Level.valueOf(level))
                .log("occurrence={} trace={} source={} stage={} code={} session={} job={} event={} attempt={} retryable={}",
                        id,trace,source,stage,code,ctx.session(),ctx.job(),ctx.event(),ctx.attempt(),retryable);
        if (ctx.tenant()==null) return;
        try {
            writer.execute(() -> {
                try {
                    // A single auto-commit statement on the dedicated thread survives caller rollback.
                    db.update("""
                        INSERT INTO diagnostic_event(occurrence_id,tenant_id,occurred_at,source,stage,level,code,
                          retryable,summary,user_id,trace_id,session_id,job_id,event_id,attempt)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?) ON CONFLICT(occurrence_id) DO NOTHING
                        """,id,ctx.tenant(),Timestamp.from(at),source,stage,level,code,retryable,summary(code),
                            ctx.user(),trace,ctx.session(),ctx.job(),ctx.event(),ctx.attempt());
                } catch (RuntimeException ex) { lost(at,1); }
            });
        } catch (RejectedExecutionException ex) { lost(at,1); }
    }

    public void afterCommit(Runnable callback) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { callback.run(); }
        });
    }

    private synchronized void lost(Instant at,int n) {
        if (gap==null || at.isBefore(gap)) gap=at;
        missed.addAndGet(n);
        dropped.increment(n);
        long now=System.currentTimeMillis(), last=lastWarning.get();
        if (now-last>60000 && lastWarning.compareAndSet(last,now))
            System.err.println("DIAGNOSTICS_WRITE_FAILED");
    }

    @Scheduled(fixedDelay=15000)
    public void heartbeat() {
        if (!enabled) return;
        Instant now=Instant.now();
        try {
            // A persisted heartbeat bounds the uncertain interval after a crash.
            if (checked==null) {
                db.update("""
                    insert into diagnostic_coverage(id,instance_id,started_at,ended_at,state)
                    select gen_random_uuid(),?,coalesce(min(started_at),?),?,'UNKNOWN'
                    from diagnostic_coverage where id=? and state='RUNNING'
                    """,instance,Timestamp.from(started),Timestamp.from(now),instance);
            }
            db.update("""
                insert into diagnostic_coverage(id,instance_id,started_at,state) values(?,?,?,'RUNNING')
                on conflict(id) do update set started_at=excluded.started_at,ended_at=null,state='RUNNING'
                """,instance,instance,Timestamp.from(now));
            Instant start;
            long count;
            synchronized (this) { start=gap; count=missed.get(); }
            if (start!=null) {
                db.update("""
                    insert into diagnostic_coverage(id,instance_id,started_at,ended_at,state,dropped_count)
                    values(?,?,?,?,'PARTIAL',?)
                    """,UUID.randomUUID(),instance,Timestamp.from(start),Timestamp.from(now),count);
                synchronized (this) { if (missed.addAndGet(-count)==0) gap=null; }
            }
            db.queryForObject("select exists(select 1 from diagnostic_event)",Boolean.class);
            checked=now;
        } catch (RuntimeException unavailable) {
            synchronized (this) { if (gap==null) gap=now; }
        }
    }

    public boolean healthy() {
        return enabled && gap==null && checked!=null && checked.isAfter(Instant.now().minusSeconds(60));
    }

    @PreDestroy
    void stop() {
        writer.shutdown();
        try {
            if (writer.awaitTermination(5,TimeUnit.SECONDS)) {
                if (enabled && checked!=null && gap==null) {
                    try {
                        db.update("delete from diagnostic_coverage where id=? and state='RUNNING'",instance);
                    } catch (RuntimeException ignored) {
                        // Keep the last heartbeat so restart marks this interval unknown.
                    }
                }
                return;
            }
        } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        lost(Instant.now(),writer.shutdownNow().size()+1);
    }
}

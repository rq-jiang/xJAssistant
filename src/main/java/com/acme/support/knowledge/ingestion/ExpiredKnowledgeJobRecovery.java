package com.acme.support.knowledge.ingestion;

import com.acme.support.diagnostics.Diagnostics;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
public class ExpiredKnowledgeJobRecovery {
    @org.springframework.beans.factory.annotation.Autowired
    private Diagnostics diagnostics;
    @org.springframework.beans.factory.annotation.Value("${app.knowledge.ingestion.max-attempts:5}")
    private int maxAttempts;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    public ExpiredKnowledgeJobRecovery(JdbcTemplate jdbc, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Scheduled(fixedDelayString = "${app.knowledge.ingestion.lease-recovery-interval:60000}")
    public void requeueExpiredJobs() {
        transactions.executeWithoutResult(status -> {
            List<ExpiredJob> jobs = jdbc.query("""
                    SELECT j.id, j.document_version_id, j.attempt_count, j.origin_trace_id,d.tenant_id
                    FROM knowledge_ingestion_job j JOIN knowledge_document_version v ON v.id=j.document_version_id
                    JOIN knowledge_document d ON d.id=v.document_id
                    WHERE j.status='PROCESSING' AND j.lease_until < now()
                    ORDER BY j.started_at
                    FOR UPDATE OF j SKIP LOCKED
                    LIMIT 20
                    """, (rs, row) -> new ExpiredJob(rs.getObject("id", UUID.class),
                    rs.getObject("document_version_id", UUID.class), rs.getInt("attempt_count"),rs.getString("origin_trace_id"),rs.getObject("tenant_id",UUID.class)));
            for (ExpiredJob job : jobs) {
                boolean retry=job.attempts()<maxAttempts;
                UUID eventId=retry ? UUID.randomUUID():null;
                var ctx=new Diagnostics.Context(job.tenant(),null,job.trace(),null,job.id(),eventId,job.attempts());
                diagnostics.afterCommit(() -> diagnostics.record(ctx,"WORKER","LEASE",retry ? "WARN":"ERROR","LEASE_EXPIRED",retry));
                if (!retry) {
                    String error="任务多次超时，请检查服务后手动重试。";
                    jdbc.update("UPDATE knowledge_ingestion_job SET status='FAILED',finished_at=now(),lease_until=NULL,last_error=? WHERE id=?",error,job.id());
                    jdbc.update("UPDATE knowledge_document_version SET status='FAILED',processed_at=now(),error_message=? WHERE id=?",error,job.versionId());
                    continue;
                }
                Instant now = Instant.now();
                jdbc.update("""
                        UPDATE knowledge_ingestion_job
                        SET status='QUEUED', stage='PARSE', lease_until=NULL,
                            last_error='Worker lease expired; task requeued'
                        WHERE id=? AND status='PROCESSING'
                        """, job.id());
                jdbc.update("UPDATE knowledge_document_version SET status='QUEUED', error_message='任务工作进程中断，已重新排队' WHERE id=?",
                        job.versionId());
                jdbc.update("INSERT INTO knowledge_outbox_event(event_id, job_id, event_type, created_at) VALUES(?,?,?,?)",
                        eventId, job.id(), "KNOWLEDGE_INGESTION_REQUESTED_RECOVERY_" + UUID.randomUUID(), Timestamp.from(now));
            }
        });
    }

    private record ExpiredJob(UUID id, UUID versionId, int attempts,String trace,UUID tenant) {}
}

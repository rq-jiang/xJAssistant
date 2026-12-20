package com.acme.support.knowledge.messaging;

import com.acme.support.diagnostics.Diagnostics;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
public class KnowledgeOutboxPublisher {
    @org.springframework.beans.factory.annotation.Autowired
    private Diagnostics diagnostics;
    private final JdbcTemplate jdbc;
    private final RabbitTemplate rabbit;
    private final ObjectMapper objectMapper;
    private final Duration confirmTimeout;

    public KnowledgeOutboxPublisher(JdbcTemplate jdbc, RabbitTemplate rabbit, ObjectMapper objectMapper,
                                    @Value("${app.knowledge.messaging.confirm-timeout:5s}") Duration confirmTimeout) {
        this.jdbc = jdbc;
        this.rabbit = rabbit;
        this.objectMapper = objectMapper;
        this.confirmTimeout = confirmTimeout;
    }

    @Scheduled(fixedDelayString = "${app.knowledge.messaging.outbox-poll-interval:1000}")
    public void publishPendingEvents() {
        List<OutboxEvent> events = claimBatch();
        for (OutboxEvent event : events) publish(event);
    }

    private List<OutboxEvent> claimBatch() {
        return jdbc.query("""
                WITH candidates AS (
                    SELECT event_id FROM knowledge_outbox_event
                    WHERE published_at IS NULL AND next_attempt_at <= now()
                      AND (lease_until IS NULL OR lease_until < now())
                    ORDER BY created_at
                    FOR UPDATE SKIP LOCKED
                    LIMIT 20
                )
                UPDATE knowledge_outbox_event event
                SET lease_until = now() + interval '30 seconds', attempt_count = attempt_count + 1
                FROM candidates
                WHERE event.event_id = candidates.event_id
                RETURNING event.event_id, event.job_id, event.event_type, event.created_at,event.attempt_count,
                    (select j.origin_trace_id from knowledge_ingestion_job j where j.id=event.job_id) as trace,
                    (select d.tenant_id from knowledge_ingestion_job j join knowledge_document_version v on j.document_version_id=v.id
                      join knowledge_document d on d.id=v.document_id where j.id=event.job_id) as tenant
                """, (rs, row) -> mapEvent(rs));
    }

    private OutboxEvent mapEvent(ResultSet rs) throws SQLException {
        return new OutboxEvent(rs.getObject("event_id", UUID.class), rs.getObject("job_id", UUID.class),
                rs.getString("event_type"), rs.getTimestamp("created_at").toInstant(),rs.getInt("attempt_count"),rs.getString("trace"),rs.getObject("tenant",UUID.class));
    }

    private void publish(OutboxEvent event) {
        var context=new Diagnostics.Context(event.tenant(),null,event.trace(),null,event.jobId(),event.eventId(),event.attempt());
        try {
            byte[] body = objectMapper.writeValueAsBytes(new KnowledgeIngestionRequested(
                    event.eventId(), event.jobId(), event.eventType(), event.createdAt()));
            Message message = MessageBuilder.withBody(body)
                    .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                    .setMessageId(event.eventId().toString())
                    .setTimestamp(Date.from(event.createdAt()))
                    .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                    .build();
            CorrelationData correlation = new CorrelationData(event.eventId().toString());
            rabbit.send(KnowledgeMessagingConfiguration.EXCHANGE, KnowledgeMessagingConfiguration.ROUTING_KEY,
                    message, correlation);
            CorrelationData.Confirm confirm = correlation.getFuture().get(confirmTimeout.toMillis(), TimeUnit.MILLISECONDS);
            if (!confirm.isAck()) throw new IllegalStateException("RabbitMQ rejected message: " + confirm.getReason());
            if (correlation.getReturned() != null) throw new IllegalStateException("RabbitMQ could not route message to a queue");
            jdbc.update("UPDATE knowledge_outbox_event SET published_at=now(), lease_until=NULL, last_error=NULL WHERE event_id=? AND published_at IS NULL",
                    event.eventId());
            if (event.attempt()>1) diagnostics.record(context,"OUTBOX","PUBLISH","INFO","RECOVERED",false);
        } catch (Exception ex) {
            diagnostics.record(context,"OUTBOX","PUBLISH","WARN","OUTBOX_FAILED",true);
            String error = Diagnostics.summary("OUTBOX_FAILED");
            jdbc.update("""
                    UPDATE knowledge_outbox_event
                    SET lease_until=NULL, last_error=?,
                        next_attempt_at=now() + LEAST(300, POWER(2, LEAST(attempt_count, 8))) * interval '1 second'
                    WHERE event_id=? AND published_at IS NULL
                    """, error, event.eventId());
        }
    }

    public record KnowledgeIngestionRequested(UUID eventId, UUID jobId, String eventType, Instant createdAt) {}
    private record OutboxEvent(UUID eventId, UUID jobId, String eventType, Instant createdAt,int attempt,String trace,UUID tenant) {}
}

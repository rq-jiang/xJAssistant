package com.acme.support.knowledge.ingestion;

import com.acme.support.diagnostics.Diagnostics;
import com.acme.support.knowledge.messaging.KnowledgeMessagingConfiguration;
import com.acme.support.knowledge.messaging.KnowledgeOutboxPublisher.KnowledgeIngestionRequested;
import com.acme.support.knowledge.storage.DocumentObjectStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.acme.support.application.Failure;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Component
public class KnowledgeIngestionWorker {
    @org.springframework.beans.factory.annotation.Autowired
    private Diagnostics diagnostics;
    private static final Logger log = LoggerFactory.getLogger(KnowledgeIngestionWorker.class);
    private final JdbcTemplate jdbc;
    private final DocumentObjectStore objectStore;
    private final TikaDocumentParser parser;
    private final HeadingAwareChunker chunker;
    private final EmbeddingProvider embeddingProvider;
    private final TransactionTemplate transactions;
    private final ObjectMapper objectMapper;
    private final int embeddingBatchSize;
    private final int maxAttempts;
    private final io.micrometer.core.instrument.MeterRegistry metrics;

    public KnowledgeIngestionWorker(io.micrometer.core.instrument.MeterRegistry metrics, JdbcTemplate jdbc, DocumentObjectStore objectStore, TikaDocumentParser parser,
                                    HeadingAwareChunker chunker, EmbeddingProvider embeddingProvider,
                                    TransactionTemplate transactions, ObjectMapper objectMapper,
                                    @Value("${app.knowledge.embedding.batch-size:32}") int embeddingBatchSize,
                                    @Value("${app.knowledge.ingestion.max-attempts:5}") int maxAttempts) {
        this.jdbc = jdbc;
        this.objectStore = objectStore;
        this.parser = parser;
        this.chunker = chunker;
        this.embeddingProvider = embeddingProvider;
        this.transactions = transactions;
        this.objectMapper = objectMapper;
        this.embeddingBatchSize = embeddingBatchSize;
        this.maxAttempts = maxAttempts;
        this.metrics=metrics;
    }

    @RabbitListener(id = "knowledge-ingestion-listener", queues = KnowledgeMessagingConfiguration.QUEUE, autoStartup = "false")
    public void onMessage(Message message) {
        KnowledgeIngestionRequested event;
        try {
            event = objectMapper.readValue(message.getBody(), KnowledgeIngestionRequested.class);
        } catch (IOException ex) {
            throw new IllegalArgumentException("无法读取知识入库消息", ex);
        }
        if (event.eventType() == null || !event.eventType().startsWith("KNOWLEDGE_INGESTION_REQUESTED")) {
            throw new IllegalArgumentException("不支持的知识入库消息类型：" + event.eventType());
        }
        process(event.jobId(),event.eventId());
    }

    private void process(UUID jobId, UUID eventId) {
        SourceDocument source = findSource(jobId);
        if (source == null) {
            log.warn("Knowledge ingestion job {} no longer exists; acknowledging stale message", jobId);
            return;
        }
        Integer attempt = claim(jobId);
        if (attempt == null) return;
        var context=new Diagnostics.Context(source.tenantId(),null,source.trace(),null,jobId,eventId,attempt);

        try {
            ParsedDocument parsed;
            try (var input = objectStore.get(source.objectKey())) {
                parsed = parser.parse(input, source.originalFilename());
            }
            validateDetectedType(source.originalFilename(), parsed.detectedContentType());
            updateStage(jobId, "CHUNK");
            List<HeadingAwareChunker.Chunk> chunks = chunker.chunk(parsed.segments());
            if (chunks.isEmpty()) throw new TikaDocumentParser.DocumentParseException("文档中没有可入库的文本块");

            updateStage(jobId, "EMBED");
            persistChunksAndEmbeddings(jobId, source, parsed, chunks);
            if (attempt>1 || source.parent()!=null)
                diagnostics.record(context,"WORKER","COMPLETE","INFO","RECOVERED",false);
            log.info("Knowledge ingestion job {} completed: {} chunks, model {}", jobId, chunks.size(), embeddingProvider.modelKey());
        } catch (TikaDocumentParser.DocumentParseException ex) {
            failPermanently(jobId, source.versionId(), "文档解析失败，请检查格式、文件完整性或是否需要 OCR。");
            metrics.counter("knowledge.ingestion.attempt.errors","code","PARSE_FAILED").increment();
            diagnostics.record(context,"WORKER","PARSE","ERROR","PARSE_FAILED",false);
        } catch (Exception ex) {
            Failure failure=Failure.classify(ex);
            String error=ex instanceof IOException ? "读取原文件失败，请检查文件存储。" : Diagnostics.summary(failure.code());
            metrics.counter("knowledge.ingestion.attempt.errors","code",failure.code()).increment();
            boolean retry = attempt < maxAttempts && (failure.retryable() || ex instanceof IOException);
            diagnostics.record(context,"WORKER",failure.code().startsWith("EMBEDDING_") ? "EMBED":"INGEST",
                    retry ? "WARN":"ERROR",failure.code(),retry);
            if (!retry) {
                failPermanently(jobId, source.versionId(), error);

                return;
            }
            markRetryable(jobId, source.versionId(), error);
            throw new IllegalStateException("知识入库任务执行失败，将由 RabbitMQ 重试", ex);
        }
    }

    private SourceDocument findSource(UUID jobId) {
        return jdbc.query("""
                SELECT j.id AS job_id, j.document_version_id, d.tenant_id, d.knowledge_base_id,
                       v.object_key, v.original_filename,j.origin_trace_id,j.parent_job_id, v.id AS version_id
                FROM knowledge_ingestion_job j
                JOIN knowledge_document_version v ON v.id=j.document_version_id
                JOIN knowledge_document d ON d.id=v.document_id
                WHERE j.id=?
                """, rs -> rs.next() ? mapSource(rs) : null, jobId);
    }

    private SourceDocument mapSource(ResultSet rs) throws SQLException {
        return new SourceDocument(rs.getObject("job_id", UUID.class), rs.getObject("version_id", UUID.class),
                rs.getObject("tenant_id", UUID.class), rs.getObject("knowledge_base_id", UUID.class),
                rs.getString("object_key"), rs.getString("original_filename"),rs.getString("origin_trace_id"),rs.getObject("parent_job_id",UUID.class));
    }

    private Integer claim(UUID jobId) {
        List<Integer> attempts = jdbc.query("""
                UPDATE knowledge_ingestion_job
                SET status='PROCESSING', stage='PARSE', attempt_count=attempt_count+1,
                    started_at=now(), finished_at=NULL, lease_until=now() + interval '30 minutes', last_error=NULL
                WHERE id=? AND (status='QUEUED' OR (status='PROCESSING' AND (lease_until IS NULL OR lease_until < now())))
                RETURNING attempt_count
                """, (rs, row) -> rs.getInt(1), jobId);
        if (attempts.isEmpty()) return null;
        jdbc.update("UPDATE knowledge_document_version SET status='PROCESSING', error_message=NULL WHERE id=?", findVersionId(jobId));
        return attempts.getFirst();
    }

    private UUID findVersionId(UUID jobId) {
        return jdbc.queryForObject("SELECT document_version_id FROM knowledge_ingestion_job WHERE id=?", UUID.class, jobId);
    }

    private void updateStage(UUID jobId, String stage) {
        jdbc.update("UPDATE knowledge_ingestion_job SET stage=?, lease_until=now() + interval '30 minutes' WHERE id=? AND status='PROCESSING'",
                stage, jobId);
    }

    private void persistChunksAndEmbeddings(UUID jobId, SourceDocument source, ParsedDocument parsed,
                                            List<HeadingAwareChunker.Chunk> chunks) {
        String modelKey = embeddingProvider.modelKey();
        for (int start = 0; start < chunks.size(); start += embeddingBatchSize) {
            updateStage(jobId, "EMBED");
            int end = Math.min(start + embeddingBatchSize, chunks.size());
            List<HeadingAwareChunker.Chunk> batch = chunks.subList(start, end);
            List<float[]> vectors = embeddingProvider.embed(batch.stream().map(HeadingAwareChunker.Chunk::content).toList());
            if (vectors.size() != batch.size()) throw new OllamaEmbeddingProvider.EmbeddingException("向量数量与文本块数量不一致");
            boolean firstBatch = start == 0;
            transactions.executeWithoutResult(status -> {
                if (firstBatch) jdbc.update("DELETE FROM knowledge_chunk WHERE document_version_id=?", source.versionId());
                for (int i = 0; i < batch.size(); i++) {
                    HeadingAwareChunker.Chunk chunk = batch.get(i);
                    UUID chunkId = UUID.randomUUID();
                    Instant now = Instant.now();
                    jdbc.update("""
                            INSERT INTO knowledge_chunk(id, tenant_id, knowledge_base_id, document_version_id,
                              chunk_index, section_path, content, created_at)
                            VALUES(?,?,?,?,?,?,?,?)
                            """, chunkId, source.tenantId(), source.knowledgeBaseId(), source.versionId(),
                            chunk.index(), chunk.sectionPath(), chunk.content(), Timestamp.from(now));
                    jdbc.update("""
                            INSERT INTO knowledge_chunk_embedding(chunk_id, model_key, embedding, created_at)
                            VALUES(?,?,CAST(? AS vector),?)
                            """, chunkId, modelKey, toPgVector(vectors.get(i)), Timestamp.from(now));
                }
            });
        }
        transactions.executeWithoutResult(status -> {
            jdbc.update("""
                    UPDATE knowledge_document_version
                    SET status='READY', parser_name=?, parser_version=?, processed_at=now(), error_message=NULL
                    WHERE id=?
                    """, parsed.parserName(), parsed.parserVersion(), source.versionId());
            jdbc.update("""
                    UPDATE knowledge_ingestion_job
                    SET status='SUCCEEDED', stage='COMPLETE', finished_at=now(), lease_until=NULL, last_error=NULL
                    WHERE id=? AND status='PROCESSING'
                    """, jobId);
        });
    }

    private void markRetryable(UUID jobId, UUID versionId, String error) {
        transactions.executeWithoutResult(status -> {
            jdbc.update("UPDATE knowledge_ingestion_job SET status='QUEUED', lease_until=NULL, last_error=? WHERE id=?", error, jobId);
            jdbc.update("UPDATE knowledge_document_version SET status='QUEUED', error_message=? WHERE id=?", error, versionId);
        });
    }

    private void failPermanently(UUID jobId, UUID versionId, String error) {
        transactions.executeWithoutResult(status -> {
            jdbc.update("UPDATE knowledge_ingestion_job SET status='FAILED', finished_at=now(), lease_until=NULL, last_error=? WHERE id=?", error, jobId);
            jdbc.update("UPDATE knowledge_document_version SET status='FAILED', processed_at=now(), error_message=? WHERE id=?", error, versionId);
        });
    }

    private void validateDetectedType(String filename, String detectedType) {
        String extension = filename.substring(filename.lastIndexOf('.') + 1).toLowerCase(java.util.Locale.ROOT);
        boolean valid = switch (extension) {
            case "pdf" -> "application/pdf".equalsIgnoreCase(detectedType);
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document".equalsIgnoreCase(detectedType);
            case "txt", "md" -> detectedType != null && (detectedType.startsWith("text/") || "application/octet-stream".equalsIgnoreCase(detectedType));
            default -> false;
        };
        if (!valid) throw new TikaDocumentParser.DocumentParseException("文件内容格式与扩展名不匹配：" + detectedType);
    }

    private static String toPgVector(float[] vector) {
        StringBuilder value = new StringBuilder("[");
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) value.append(',');
            value.append(Float.toString(vector[i]));
        }
        return value.append(']').toString();
    }

    private record SourceDocument(UUID jobId, UUID versionId, UUID tenantId, UUID knowledgeBaseId,
                                  String objectKey, String originalFilename, String trace, UUID parent) {}
}

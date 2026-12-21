package com.acme.support.knowledge.application;

import com.acme.support.knowledge.storage.DocumentObjectStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import java.io.IOException;
import java.sql.Timestamp;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class KnowledgeAdminService {
    private final JdbcTemplate jdbc;
    private final DocumentObjectStore objectStore;
    private final TransactionTemplate transactions;
    private final TenantKnowledgeRevisionService knowledgeRevisions;
    private final long maxFileSize;

    public KnowledgeAdminService(JdbcTemplate jdbc, DocumentObjectStore objectStore,
                                 TransactionTemplate transactions,
                                 TenantKnowledgeRevisionService knowledgeRevisions,
                                 @Value("${app.knowledge.upload.max-size}") long maxFileSize) {
        this.jdbc=jdbc; this.objectStore=objectStore; this.transactions=transactions;
        this.knowledgeRevisions=knowledgeRevisions; this.maxFileSize=maxFileSize;
    }

    @org.springframework.beans.factory.annotation.Autowired
    private com.acme.support.access.AccessService access;

    @org.springframework.transaction.annotation.Transactional
    public KnowledgeBaseView createKnowledgeBase(UUID tenantId, UUID userId, String name, String description) {
        var actor=new com.acme.support.access.AccessService.Actor(tenantId,userId);
        access.lock(actor,null);
        String normalized=name.trim();
        if (normalized.isBlank()) throw new KnowledgeInputException("知识库名称不能为空");
        UUID id=UUID.randomUUID(); Instant now=Instant.now();
        try {
            jdbc.update("""
                    INSERT INTO knowledge_base(id, tenant_id, name, description, created_by, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """, id, tenantId, normalized, description == null ? null : description.trim(), userId,
                    Timestamp.from(now), Timestamp.from(now));
        } catch (org.springframework.dao.DuplicateKeyException ex) {
            throw new KnowledgeInputException("该知识库名称已存在");
        }
        access.audit(actor,"CREATE_LIBRARY",id,java.util.Map.of(),java.util.Map.of("visibility","RESTRICTED"));
        return new KnowledgeBaseView(id, normalized, description, now, now);
    }

    public List<KnowledgeBaseView> listKnowledgeBases(UUID tenantId) {
        return jdbc.query("""
                SELECT id, name, description, created_at, updated_at FROM knowledge_base
                WHERE tenant_id=? ORDER BY created_at DESC
                """, (rs, row) -> new KnowledgeBaseView(rs.getObject("id", UUID.class), rs.getString("name"),
                rs.getString("description"), rs.getTimestamp("created_at").toInstant(), rs.getTimestamp("updated_at").toInstant()), tenantId);
    }

    public List<DocumentView> listDocuments(UUID tenantId, UUID knowledgeBaseId) {
        requireKnowledgeBase(tenantId, knowledgeBaseId);
        return jdbc.query("""
                SELECT d.id, d.title, d.updated_at, v.id AS latest_version_id, v.version_number, v.status AS version_status,
                       pv.version_number AS published_version, d.published_version_id,
                       j.id AS job_id, j.status AS job_status, j.stage, j.attempt_count, j.last_error
                FROM knowledge_document d
                LEFT JOIN LATERAL (
                    SELECT id, version_number, status FROM knowledge_document_version
                    WHERE document_id=d.id ORDER BY version_number DESC LIMIT 1
                ) v ON TRUE
                LEFT JOIN knowledge_document_version pv ON pv.id=d.published_version_id
                LEFT JOIN LATERAL (
                    SELECT id, status, stage, attempt_count, last_error FROM knowledge_ingestion_job
                    WHERE document_version_id=(SELECT id FROM knowledge_document_version WHERE document_id=d.id ORDER BY version_number DESC LIMIT 1)
                    ORDER BY created_at DESC LIMIT 1
                ) j ON TRUE
                WHERE d.tenant_id=? AND d.knowledge_base_id=? AND d.archived_at IS NULL
                ORDER BY d.updated_at DESC
                """, (rs, row) -> new DocumentView(rs.getObject("id", UUID.class), rs.getString("title"),
                rs.getTimestamp("updated_at").toInstant(), rs.getObject("latest_version_id", UUID.class),
                (Integer) rs.getObject("version_number"), rs.getString("version_status"),
                (Integer) rs.getObject("published_version"), rs.getObject("published_version_id", UUID.class),
                rs.getObject("job_id", UUID.class), rs.getString("job_status"), rs.getString("stage"),
                (Integer) rs.getObject("attempt_count"), safeError(rs.getString("last_error"))), tenantId, knowledgeBaseId);
    }

    private static String safeError(String value) {
        if (value==null) return null;
        return switch (value) {
            case "文档解析失败，请检查格式、文件完整性或是否需要 OCR。","任务多次超时，请检查服务后手动重试。",
                 "读取原文件失败，请检查文件存储。","向量服务超时","生成服务超时","数据服务异常" -> value;
            default -> "入库异常，请按任务编号查看诊断记录。";
        };
    }

    public void publishVersion(UUID tenantId, UUID knowledgeBaseId, UUID documentId, UUID versionId) {
        requireKnowledgeBase(tenantId, knowledgeBaseId);
        transactions.executeWithoutResult(status -> {
            List<PublicationState> publicationStates=jdbc.query("""
                    SELECT v.status, d.published_version_id FROM knowledge_document_version v
                    JOIN knowledge_document d ON d.id=v.document_id
                    WHERE v.id=? AND v.document_id=? AND d.knowledge_base_id=? AND d.tenant_id=?
                    FOR UPDATE OF d, v
                    """, (rs, row) -> new PublicationState(rs.getString("status"), rs.getObject("published_version_id", UUID.class)),
                    versionId, documentId, knowledgeBaseId, tenantId);
            if (publicationStates.isEmpty()) throw new KnowledgeNotFoundException("找不到该文档版本");
            PublicationState publicationState=publicationStates.get(0);
            String versionStatus=publicationState.status();
            if (!"READY".equals(versionStatus) && !"PUBLISHED".equals(versionStatus)) {
                throw new KnowledgeInputException("文档处理完成后才能发布");
            }
            jdbc.update("""
                    UPDATE knowledge_document_version SET status='SUPERSEDED'
                    WHERE id=(SELECT published_version_id FROM knowledge_document WHERE id=?) AND id<>?
                      AND status='PUBLISHED'
                    """, documentId, versionId);
            jdbc.update("UPDATE knowledge_document_version SET status='PUBLISHED' WHERE id=? AND status='READY'", versionId);
            jdbc.update("UPDATE knowledge_document SET published_version_id=?, updated_at=now() WHERE id=?", versionId, documentId);
            if (!versionId.equals(publicationState.publishedVersionId())) knowledgeRevisions.increment(tenantId);
        });
    }

    public IngestionJobView uploadDocument(UUID tenantId, UUID userId, UUID knowledgeBaseId, MultipartFile file) {
        return saveUpload(tenantId, userId, knowledgeBaseId, null, file);
    }

    public IngestionJobView uploadVersion(UUID tenantId, UUID userId, UUID knowledgeBaseId, UUID documentId, MultipartFile file) {
        return saveUpload(tenantId, userId, knowledgeBaseId, documentId, file);
    }

    public IngestionJobView retryJob(UUID tenantId, UUID jobId) {
        return transactions.execute(status -> {
            var versions=jdbc.query("""
                    SELECT v.id FROM knowledge_ingestion_job j
                    JOIN knowledge_document_version v ON v.id=j.document_version_id
                    JOIN knowledge_document d ON d.id=v.document_id
                    WHERE j.id=? AND d.tenant_id=? AND d.archived_at IS NULL
                      AND j.status='FAILED' AND v.status='FAILED'
                      AND NOT EXISTS (SELECT 1 FROM knowledge_ingestion_job newer
                          WHERE newer.document_version_id=v.id AND newer.created_at>j.created_at)
                    FOR UPDATE OF v
                    """, (rs,row) -> rs.getObject(1,UUID.class),jobId,tenantId);
            if (versions.isEmpty()) throw new KnowledgeInputException("该任务不可重试，请刷新任务状态。");
            UUID versionId=versions.getFirst();
            UUID next=UUID.randomUUID();
            jdbc.update("UPDATE knowledge_document_version SET status='QUEUED',error_message=NULL,processed_at=NULL WHERE id=?",versionId);
            jdbc.update("""
                    INSERT INTO knowledge_ingestion_job(id,document_version_id,status,stage,created_at,origin_trace_id,parent_job_id)
                    VALUES (?,?,'QUEUED','PARSE',now(),?,?)
                    """,next,versionId,org.slf4j.MDC.get("traceId"),jobId);
            jdbc.update("INSERT INTO knowledge_outbox_event(event_id,job_id,event_type,created_at) VALUES(?,?,?,now())",
                    UUID.randomUUID(),next,"KNOWLEDGE_INGESTION_REQUESTED");
            return getJob(tenantId,next);
        });
    }

    public IngestionJobView getJob(UUID tenantId, UUID jobId) {
        IngestionJobView job=jdbc.query("""
                SELECT j.id, j.document_version_id, j.status, j.stage, j.attempt_count, j.last_error,
                       j.created_at, j.started_at, j.finished_at
                FROM knowledge_ingestion_job j
                JOIN knowledge_document_version v ON v.id=j.document_version_id
                JOIN knowledge_document d ON d.id=v.document_id
                WHERE j.id=? AND d.tenant_id=?
                """, rs -> rs.next() ? new IngestionJobView(rs.getObject("id", UUID.class),
                rs.getObject("document_version_id", UUID.class), rs.getString("status"), rs.getString("stage"),
                rs.getInt("attempt_count"), safeError(rs.getString("last_error")), instant(rs, "created_at"), instant(rs, "started_at"), instant(rs, "finished_at")) : null,
                jobId, tenantId);
        if (job==null) throw new KnowledgeNotFoundException("找不到该入库任务");
        return job;
    }

    private IngestionJobView saveUpload(UUID tenantId, UUID userId, UUID knowledgeBaseId, UUID existingDocumentId, MultipartFile file) {
        validateFile(file);
        requireKnowledgeBase(tenantId, knowledgeBaseId);
        if (existingDocumentId != null && jdbc.queryForObject("SELECT count(*) FROM knowledge_document WHERE id=? AND knowledge_base_id=? AND tenant_id=? AND archived_at IS NULL",
                Integer.class, existingDocumentId, knowledgeBaseId, tenantId) == 0) throw new KnowledgeNotFoundException("找不到该文档");

        String suppliedName=file.getOriginalFilename() == null ? "document" : file.getOriginalFilename().replace('\\', '/');
        final String originalName=suppliedName.substring(suppliedName.lastIndexOf('/')+1);
        String extension=extension(originalName);
        String contentType=switch (extension) {
            case "pdf" -> "application/pdf";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "txt" -> "text/plain";
            case "md" -> "text/markdown";
            default -> throw new KnowledgeInputException("仅支持 PDF、DOCX、TXT 和 Markdown 文件");
        };
        UUID documentId=existingDocumentId == null ? UUID.randomUUID() : existingDocumentId;
        UUID versionId=UUID.randomUUID(); UUID jobId=UUID.randomUUID();
        String objectKey=tenantId+"/"+knowledgeBaseId+"/"+documentId+"/"+versionId+"."+extension;
        MessageDigest digest=sha256();
        try (var input=new DigestInputStream(file.getInputStream(), digest)) {
            objectStore.put(objectKey, input);
        } catch (IOException ex) { throw new KnowledgeInputException("文件保存失败，请重试"); }
        String checksum=HexFormat.of().formatHex(digest.digest());
        Instant now=Instant.now(); String title=existingDocumentId == null ? titleFromFilename(originalName) : null;
        try {
            return transactions.execute(status -> {
                if (existingDocumentId == null) {
                    jdbc.update("INSERT INTO knowledge_document(id, knowledge_base_id, tenant_id, title, created_by, created_at, updated_at) VALUES(?,?,?,?,?,?,?)",
                            documentId, knowledgeBaseId, tenantId, title, userId, Timestamp.from(now), Timestamp.from(now));
                } else {
                    jdbc.update("UPDATE knowledge_document SET updated_at=? WHERE id=? AND tenant_id=?", Timestamp.from(now), documentId, tenantId);
                }
                Integer latest=jdbc.queryForObject("SELECT COALESCE(MAX(version_number),0) FROM knowledge_document_version WHERE document_id=?", Integer.class, documentId);
                int version=latest+1;
                jdbc.update("""
                        INSERT INTO knowledge_document_version(id, document_id, version_number, original_filename, content_type,
                          object_key, sha256, size_bytes, status, uploaded_by, created_at)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?)
                        """, versionId, documentId, version, originalName, contentType, objectKey, checksum, file.getSize(), "QUEUED", userId, Timestamp.from(now));
                jdbc.update("INSERT INTO knowledge_ingestion_job(id, document_version_id, status, stage, attempt_count, created_at, origin_trace_id) VALUES(?,?,?,?,?,?,?)",
                        jobId, versionId, "QUEUED", "PARSE", 0, Timestamp.from(now),org.slf4j.MDC.get("traceId"));
                jdbc.update("INSERT INTO knowledge_outbox_event(event_id, job_id, event_type, created_at) VALUES(?,?,?,?)",
                        UUID.randomUUID(), jobId, "KNOWLEDGE_INGESTION_REQUESTED", Timestamp.from(now));
                return new IngestionJobView(jobId, versionId, "QUEUED", "PARSE", 0, null, now, null, null);
            });
        } catch (RuntimeException ex) {
            try { objectStore.delete(objectKey); } catch (IOException cleanup) { ex.addSuppressed(cleanup); }
            throw ex;
        }
    }

    private void validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) throw new KnowledgeInputException("请选择一个非空文件");
        if (file.getSize()>maxFileSize) throw new KnowledgeInputException("文件不能超过 "+(maxFileSize/(1024*1024))+" MB");
        String filename=file.getOriginalFilename();
        if (filename == null || !List.of("pdf","docx","txt","md").contains(extension(filename))) {
            throw new KnowledgeInputException("仅支持 PDF、DOCX、TXT 和 Markdown 文件");
        }
    }
    private String extension(String filename) {
        int dot=filename.lastIndexOf('.');
        return dot<0 ? "" : filename.substring(dot+1).toLowerCase(Locale.ROOT);
    }
    private String titleFromFilename(String filename) {
        int dot=filename.lastIndexOf('.');
        String title=dot>0 ? filename.substring(0,dot) : filename;
        return title.length()>300 ? title.substring(0,300) : title;
    }
    private void requireKnowledgeBase(UUID tenantId, UUID knowledgeBaseId) {
        Integer count=jdbc.queryForObject("SELECT count(*) FROM knowledge_base WHERE id=? AND tenant_id=?", Integer.class, knowledgeBaseId, tenantId);
        if (count==null || count==0) throw new KnowledgeNotFoundException("找不到该知识库");
    }
    private MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }
    private static Instant instant(java.sql.ResultSet rs, String column) throws java.sql.SQLException {
        var value=rs.getTimestamp(column); return value==null ? null : value.toInstant();
    }

    public record KnowledgeBaseView(UUID id, String name, String description, Instant createdAt, Instant updatedAt) {}
    private record PublicationState(String status, UUID publishedVersionId) {}
    public record DocumentView(UUID id, String title, Instant updatedAt, UUID latestVersionId,
                               Integer latestVersion, String versionStatus,
                               Integer publishedVersion, UUID publishedVersionId,
                               UUID latestJobId, String jobStatus, String stage, Integer attemptCount, String lastError) {}
    public record IngestionJobView(UUID id, UUID documentVersionId, String status, String stage, int attemptCount,
                                   String lastError, Instant createdAt, Instant startedAt, Instant finishedAt) {}
    public static class KnowledgeInputException extends RuntimeException { public KnowledgeInputException(String message) { super(message); } }
    public static class KnowledgeNotFoundException extends RuntimeException { public KnowledgeNotFoundException(String message) { super(message); } }
}

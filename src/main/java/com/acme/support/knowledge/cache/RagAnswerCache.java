package com.acme.support.knowledge.cache;

import com.acme.support.access.AccessScope;
import com.acme.support.domain.AnswerCitation;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.text.Normalizer;
import java.time.Instant;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class RagAnswerCache {
    private static final TypeReference<List<AnswerCitation>> CITATIONS_TYPE=new TypeReference<>() {};

    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;
    private final boolean enabled;
    private final double similarityThreshold;
    private final int dimensions;
    private final Duration ttl;

    public RagAnswerCache(JdbcTemplate jdbc, ObjectMapper objectMapper,
                          @Value("${app.rag.cache.enabled:true}") boolean enabled,
                          @Value("${app.rag.cache.similarity-threshold:0.96}") double similarityThreshold,
                          @Value("${app.knowledge.embedding.dimensions:1024}") int dimensions,
                          @Value("${app.rag.cache.ttl:168h}") Duration ttl) {
        this.jdbc=jdbc;
        this.objectMapper=objectMapper;
        this.enabled=enabled;
        this.similarityThreshold=similarityThreshold;
        this.dimensions=dimensions;
        this.ttl=ttl;
    }

    public boolean isEnabled() { return enabled; }

    public Optional<CachedAnswer> findExact(AccessScope scope, String question, String generationFingerprint) {
        if (!enabled) return Optional.empty();
        String normalized=normalize(question);
        if (normalized.isBlank()) return Optional.empty();
        return jdbc.query("""
                SELECT c.id, c.answer, c.citations_json::text AS citations_json
                FROM rag_answer_cache c
                JOIN tenant_knowledge_revision r ON r.tenant_id=c.tenant_id AND r.revision=c.knowledge_revision
                WHERE c.tenant_id=? AND c.knowledge_revision=? AND c.access_revision=? AND c.scope_hash=?
                  AND jsonb_array_length(c.citations_json)>0 AND NOT EXISTS (
                      SELECT 1 FROM jsonb_array_elements(c.citations_json) item
                      WHERE NOT EXISTS (SELECT 1 FROM knowledge_document d
                           WHERE d.id=(item->>'documentId')::uuid AND d.tenant_id=c.tenant_id
                             AND d.knowledge_base_id=ANY(?)))
                  AND c.normalized_question=? AND c.generation_fingerprint=? AND c.expires_at>now()
                ORDER BY c.created_at DESC LIMIT 1
                """, (rs, row) -> map(rs.getObject("id", UUID.class), rs.getString("answer"), rs.getString("citations_json")),
                scope.tenantId(), scope.knowledgeRevision(), scope.revision(), scope.fingerprint(), scope.ids(), normalized, generationFingerprint).stream().findFirst().map(this::recordHit);
    }

    public Optional<CachedAnswer> findSimilar(AccessScope scope, float[] vector, String generationFingerprint) {
        if (!enabled) return Optional.empty();
        String pgVector=toPgVector(vector);
        return jdbc.query("""
                SELECT c.id, c.answer, c.citations_json::text AS citations_json,
                       1 - (c.question_embedding <=> CAST(? AS vector)) AS score
                FROM rag_answer_cache c
                JOIN tenant_knowledge_revision r ON r.tenant_id=c.tenant_id AND r.revision=c.knowledge_revision
                WHERE c.tenant_id=? AND c.knowledge_revision=? AND c.access_revision=? AND c.scope_hash=?
                  AND jsonb_array_length(c.citations_json)>0 AND NOT EXISTS (
                      SELECT 1 FROM jsonb_array_elements(c.citations_json) item
                      WHERE NOT EXISTS (SELECT 1 FROM knowledge_document d
                           WHERE d.id=(item->>'documentId')::uuid AND d.tenant_id=c.tenant_id
                             AND d.knowledge_base_id=ANY(?)))
                  AND c.generation_fingerprint=? AND c.expires_at>now()
                  AND 1 - (c.question_embedding <=> CAST(? AS vector)) >= ?
                ORDER BY c.question_embedding <=> CAST(? AS vector)
                LIMIT 1
                """, (rs, row) -> map(rs.getObject("id", UUID.class), rs.getString("answer"), rs.getString("citations_json")),
                pgVector, scope.tenantId(), scope.knowledgeRevision(), scope.revision(), scope.fingerprint(), scope.ids(), generationFingerprint, pgVector, similarityThreshold, pgVector)
                .stream().findFirst().map(this::recordHit);
    }

    public void store(AccessScope scope, long revision, String question, float[] vector,
                      String generationFingerprint, String answer, List<AnswerCitation> citations) {
        if (!enabled || citations==null || citations.isEmpty() || answer==null || answer.isBlank()) return;
        String normalized=normalize(question);
        if (normalized.isBlank() || normalized.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>2400) return;
        String citationsJson;
        try { citationsJson=objectMapper.writeValueAsString(citations); }
        catch (IOException ex) { throw new IllegalStateException("无法序列化问答缓存引用", ex); }
        jdbc.update("""
                INSERT INTO rag_answer_cache(id, tenant_id, knowledge_revision, normalized_question, question,
                    question_embedding, generation_fingerprint, answer, citations_json, created_at, expires_at, access_revision, scope_hash)
                SELECT ?, r.tenant_id, r.revision, ?, ?, CAST(? AS vector), ?, ?, CAST(? AS jsonb), now(), ?, ?, ?
                FROM tenant_knowledge_revision r
                WHERE r.tenant_id=? AND r.revision=?
                  AND EXISTS (SELECT 1 FROM access_revision a WHERE a.tenant_id=r.tenant_id AND a.revision=?)
                ON CONFLICT ON CONSTRAINT cache_by_scope
                DO UPDATE SET question=EXCLUDED.question, question_embedding=EXCLUDED.question_embedding,
                    answer=EXCLUDED.answer, citations_json=EXCLUDED.citations_json,
                    hit_count=0, created_at=now(), last_hit_at=NULL, expires_at=EXCLUDED.expires_at
                """, UUID.randomUUID(), normalized, question, toPgVector(vector), generationFingerprint,
                answer, citationsJson, java.sql.Timestamp.from(Instant.now().plus(ttl)), scope.revision(), scope.fingerprint(),
                scope.tenantId(), revision, scope.revision());
    }

    @Scheduled(fixedDelayString="${app.rag.cache.cleanup-interval:3600000}")
    public void removeExpired() {
        if (enabled) jdbc.update("DELETE FROM rag_answer_cache WHERE expires_at<=now()");
    }

    private CachedAnswer map(UUID id, String answer, String citationsJson) {
        try { return new CachedAnswer(id, answer, objectMapper.readValue(citationsJson, CITATIONS_TYPE)); }
        catch (IOException ex) { throw new IllegalStateException("无法读取问答缓存引用", ex); }
    }

    private CachedAnswer recordHit(CachedAnswer answer) {
        jdbc.update("UPDATE rag_answer_cache SET hit_count=hit_count+1, last_hit_at=now() WHERE id=?", answer.id());
        return answer;
    }

    private String normalize(String question) {
        return Normalizer.normalize(question, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
                .replaceAll("[\\p{P}\\p{Z}\\s]+", "");
    }

    private String toPgVector(float[] vector) {
        if (vector.length!=dimensions) throw new IllegalStateException("缓存查询向量维度不匹配：期望 "+dimensions+" 维");
        return "["+Arrays.stream(toDoubleArray(vector)).mapToObj(Double::toString).collect(java.util.stream.Collectors.joining(","))+"]";
    }

    private double[] toDoubleArray(float[] vector) {
        double[] values=new double[vector.length];
        for (int i=0;i<vector.length;i++) values[i]=vector[i];
        return values;
    }

    public record CachedAnswer(UUID id, String content, List<AnswerCitation> citations) {}
}

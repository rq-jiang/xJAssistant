package com.acme.support.knowledge.retrieval;

import com.acme.support.access.AccessScope;
import com.acme.support.domain.AnswerCitation;
import com.acme.support.knowledge.ingestion.EmbeddingProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.List;
import java.util.UUID;

@Service
public class KnowledgeRetriever {
    private final JdbcTemplate jdbc;
    private final EmbeddingProvider embeddings;
    private final int topK;
    private final double minScore;

    public KnowledgeRetriever(JdbcTemplate jdbc, EmbeddingProvider embeddings,
                              @Value("${app.rag.retrieval.top-k:6}") int topK,
                              @Value("${app.rag.retrieval.min-score:0.35}") double minScore) {
        this.jdbc=jdbc; this.embeddings=embeddings; this.topK=Math.max(1, Math.min(topK, 20)); this.minScore=minScore;
    }

    public List<AnswerCitation> retrieve(String question, AccessScope scope) {
        return retrieve(question, scope, embedQuery(question));
    }

    public float[] embedQuery(String question) {
        return embeddings.embed(List.of(question)).getFirst();
    }

    public String embeddingModelKey() {
        return embeddings.modelKey()+":"+embeddings.dimensions();
    }

    public List<AnswerCitation> retrieve(String question, AccessScope scope, float[] vector) {
        var hits=jdbc.query("""
                SELECT v.id AS version_id, c.id AS chunk_id, d.id AS document_id, d.title AS document_title, c.section_path,
                       c.chunk_index, c.content,
                       1 - (e.embedding <=> CAST(? AS vector)) AS score
                FROM knowledge_chunk_embedding e
                JOIN knowledge_chunk c ON c.id=e.chunk_id
                JOIN knowledge_document_version v ON v.id=c.document_version_id
                JOIN knowledge_document d ON d.id=v.document_id
                WHERE e.model_key=? AND c.tenant_id=? AND d.tenant_id=?
                  AND d.knowledge_base_id=ANY(?)
                  AND d.archived_at IS NULL AND d.published_version_id=v.id
                ORDER BY e.embedding <=> CAST(? AS vector)
                LIMIT ?
                """, (rs, row) -> {
            String content=rs.getString("content");
            String excerpt=content.length()<=720 ? content : content.substring(0, 720)+"…";
            return new AnswerCitation(rs.getObject("document_id", UUID.class), rs.getString("document_title"),
                    rs.getString("section_path"), rs.getInt("chunk_index"), excerpt, rs.getDouble("score"),
                    rs.getObject("version_id",UUID.class),rs.getObject("chunk_id",UUID.class),null,"EXACT");
        }, toPgVector(vector), embeddings.modelKey(), scope.tenantId(), scope.tenantId(), scope.ids(), toPgVector(vector), topK)
                .stream().filter(hit -> hit.score() >= minScore).toList();
        return java.util.stream.IntStream.range(0,hits.size()).mapToObj(i->hits.get(i).located(i+1,"EXACT")).toList();
    }

    private String toPgVector(float[] vector) {
        if (vector.length!=embeddings.dimensions()) throw new IllegalStateException("查询向量维度与知识库向量不匹配");
        return "["+Arrays.stream(toDoubleArray(vector)).mapToObj(Double::toString).collect(java.util.stream.Collectors.joining(","))+"]";
    }

    private double[] toDoubleArray(float[] vector) {
        double[] values=new double[vector.length];
        for (int i=0;i<vector.length;i++) values[i]=vector[i];
        return values;
    }
}

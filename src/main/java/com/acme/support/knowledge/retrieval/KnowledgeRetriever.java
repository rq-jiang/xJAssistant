package com.acme.support.knowledge.retrieval;

import com.acme.support.access.AccessScope;
import com.acme.support.domain.AnswerCitation;
import com.acme.support.diagnostics.RagObservation;
import static com.acme.support.diagnostics.RagObservation.Stage.*;
import com.acme.support.knowledge.ingestion.EmbeddingProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.dao.QueryTimeoutException;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

@Service
public class KnowledgeRetriever {
    private final JdbcTemplate jdbc;
    private final EmbeddingProvider embeddings;
    private final int topK;
    private final double minScore;

    private final TransactionTemplate read;
    private final String mode;
    private final int max;
    private final int budget;
    private final boolean filter;
    private final RetrievalMetrics metrics;

    public KnowledgeRetriever(PlatformTransactionManager tx, RetrievalMetrics metrics,
                              @Value("${app.rag.retrieval.mode:vector}") String mode,
                              @Value("${app.rag.retrieval.max-chunks:6}") int max,
                              @Value("${app.rag.retrieval.token-budget:1200}") int budget,
                              @Value("${app.rag.retrieval.filter-citations:false}") boolean filter,
                              JdbcTemplate jdbc, EmbeddingProvider embeddings,
                              @Value("${app.rag.retrieval.top-k:6}") int topK,
                              @Value("${app.rag.retrieval.min-score:0.35}") double minScore) {
        if (!List.of("vector","hybrid","ranked").contains(mode) || max<1 || max>6 || budget<1)
            throw new IllegalArgumentException("检索配置无效");
        this.mode=mode; this.max=max; this.budget=budget; this.metrics=metrics; this.filter=filter;
        read=new TransactionTemplate(tx);
        read.setReadOnly(true);
        read.setIsolationLevel(TransactionTemplate.ISOLATION_REPEATABLE_READ);
        this.jdbc=jdbc; this.embeddings=embeddings; this.topK=Math.max(1, Math.min(topK, 20)); this.minScore=minScore;
    }

    public List<AnswerCitation> retrieve(String question, AccessScope scope) {
        return retrieve(question, scope, embedQuery(question));
    }

    public String mode() { return mode; }
    public boolean optimized() { return !mode.equals("vector"); }

    public float[] embedQuery(String question) {
        return embeddings.embed(List.of(question)).getFirst();
    }

    public String embeddingModelKey() {
        return Relevance.VERSION+":"+embeddings.modelKey()+":"+embeddings.dimensions()+":"+mode+":"+max+":"+budget+":"+filter+":"+minScore+":"+topK;
    }

    public List<AnswerCitation> retrieve(String question, AccessScope scope, float[] vector) {
        var hits=vectorHits(scope,vector,topK);
        metrics.candidates(hits,List.of(),hits,hits,hits,"vector");
        return EvidenceSelector.numbered(hits);
    }

    private List<AnswerCitation> vectorHits(AccessScope scope,float[] vector,int limit) {
        return jdbc.query("""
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
                ORDER BY e.embedding <=> CAST(? AS vector), c.id
                LIMIT ?
                """, this::citation, toPgVector(vector), embeddings.modelKey(),scope.tenantId(),scope.tenantId(),
                scope.ids(),toPgVector(vector),limit).stream().filter(hit->hit.score()>=minScore).toList();
    }

    private AnswerCitation citation(java.sql.ResultSet rs,int row) throws java.sql.SQLException {
        String content=rs.getString("content");
        String excerpt=!optimized() && content.length()>720?content.substring(0,720)+"…":content;
        return new AnswerCitation(rs.getObject("document_id",UUID.class),rs.getString("document_title"),
                rs.getString("section_path"),rs.getInt("chunk_index"),excerpt,rs.getDouble("score"),
                rs.getObject("version_id",UUID.class),rs.getObject("chunk_id",UUID.class),null,"EXACT");
    }

    private List<AnswerCitation> lexicalHits(QueryPlanner.Plan plan,AccessScope scope) {
        var terms=Relevance.terms(plan.query());
        if (terms.isEmpty()) return List.of();
        jdbc.execute("SET LOCAL statement_timeout = '300ms'");
        return jdbc.query("""
                WITH visible AS MATERIALIZED (
                    SELECT v.id AS version_id,c.id AS chunk_id,d.id AS document_id,d.title AS document_title,
                        c.section_path,c.chunk_index,c.content,
                        upper(normalize(concat_ws(' ',d.title,c.section_path,c.content),NFKC)) AS body
                    FROM knowledge_chunk c
                    JOIN knowledge_document_version v ON v.id=c.document_version_id
                    JOIN knowledge_document d ON d.id=v.document_id
                    WHERE c.tenant_id=? AND d.tenant_id=? AND d.knowledge_base_id=ANY(?)
                      AND d.archived_at IS NULL AND d.published_version_id=v.id)
                SELECT visible.*,ranked.score FROM visible CROSS JOIN LATERAL (
                    SELECT sum(CASE WHEN position('-' in term)>0 THEN 50 ELSE 1 END) AS score
                    FROM unnest(?) AS terms(term) WHERE position(term in body)>0
                ) ranked WHERE ranked.score>0
                ORDER BY ranked.score DESC,chunk_id LIMIT 12
                """,this::citation,scope.tenantId(),scope.tenantId(),scope.ids(),new SqlArrayValue("text",terms.toArray()));
    }

    private record Channels(List<AnswerCitation> vector,List<AnswerCitation> lexical,boolean stale) {}

    private Channels readChannels(QueryPlanner.Plan plan,AccessScope scope,float[] vector,boolean fallback) {
        return read.execute(status->{
            long revision=jdbc.queryForObject("SELECT coalesce((SELECT revision FROM tenant_knowledge_revision WHERE tenant_id=?),1)",
                    Long.class,scope.tenantId());
            if (fallback) {
                long acl=jdbc.queryForObject("SELECT coalesce((SELECT revision FROM access_revision WHERE tenant_id=?),1)",
                        Long.class,scope.tenantId());
                if (revision!=scope.knowledgeRevision() || acl!=scope.revision())
                    throw new org.springframework.dao.DataAccessResourceFailureException("检索快照已失效");
            }
            var hits=vectorHits(scope,vector,12);
            var words=fallback?List.<AnswerCitation>of():lexicalHits(plan,scope);
            return new Channels(hits,words,revision!=scope.knowledgeRevision());
        });
    }

    public EvidenceSelector.Selection search(QueryPlanner.Plan plan,AccessScope scope,float[] vector) {
        return search(plan,scope,vector,null);
    }

    public EvidenceSelector.Selection search(QueryPlanner.Plan plan, AccessScope scope, float[] vector, RagObservation obs) {
        Channels channels;
        boolean fallback=false;
        try { channels=RagObservation.measure(obs,RETRIEVE,()->readChannels(plan,scope,vector,false)); }
        catch (QueryTimeoutException ex) {
            if (Thread.currentThread().isInterrupted()) throw new java.util.concurrent.CancellationException();
            if (obs != null) obs.fallback();
            channels=RagObservation.measure(obs,RETRIEVE,()->readChannels(plan,scope,vector,true));
            fallback=true;
        }
        var hits=channels;
        if (obs != null) obs.channels(hits.vector.size(),fallback ? null : hits.lexical.size(),hits.stale);
        var result=RagObservation.measure(obs,SELECT,()->EvidenceSelector.select(plan,hits.vector,hits.lexical,max,budget,
                mode.equals("ranked"),System.nanoTime()+100_000_000L));
        if (obs != null) obs.selected(result.fused().size(),
                mode.equals("ranked") && !result.selection().degraded() ? result.ranked().size() : null,
                result.selection().degraded());
        metrics.breakdown(result.diagnostics());
        var selection=result.selection();
        boolean degraded=fallback || channels.stale || selection.degraded();
        metrics.candidates(channels.vector,channels.lexical,result.fused(),result.ranked(),selection.hits(),
                fallback?"lexical_timeout":channels.stale?"revision_changed":selection.degraded()?"rank_timeout":mode);
        return new EvidenceSelector.Selection(selection.hits(),degraded,selection.insufficient());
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

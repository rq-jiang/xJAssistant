package com.acme.support.diagnostics;

import com.acme.support.diagnostics.RagObservation.Attempt;
import com.acme.support.diagnostics.RagObservation.Item;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
public class RagObservationRepository {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public RagObservationRepository(JdbcTemplate jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        tx = new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    void append(UUID tenant, Item item) {
        tx.executeWithoutResult(status -> {
            jdbc.execute("SET LOCAL lock_timeout = '250ms'");
            jdbc.execute("SET LOCAL statement_timeout = '1s'");
            long seq = jdbc.queryForObject("""
                INSERT INTO rag_obs_cursor(tenant_id,last_seq) VALUES (?,1)
                ON CONFLICT (tenant_id) DO UPDATE SET last_seq=rag_obs_cursor.last_seq+1
                RETURNING last_seq
                """, Long.class, tenant);
            int slot = (int)((seq-1)%100);
            jdbc.update("DELETE FROM rag_observation WHERE tenant_id=? AND slot=?",tenant,slot);
            jdbc.update("""
                INSERT INTO rag_observation(tenant_id,slot,seq,observation_id,finished_at,outcome,path,mode,
                    cache_error,lexical_timeout,revision_changed,rank_timeout,vector_n,lexical_n,fused_n,ranked_n,
                    sent_n,total_ms,cache_ms,embed_ms,retrieve_ms,select_ms,generate_ms)
                VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """, tenant,slot,seq,item.observationId(),Timestamp.from(item.finishedAt()),item.outcome(),item.path(),item.mode(),
                    item.cacheError(),item.lexicalTimeout(),item.revisionChanged(),item.rankTimeout(),item.vectorN(),
                    item.lexicalN(),item.fusedN(),item.rankedN(),item.sentN(),item.totalMs(),item.cacheMs(),item.embedMs(),
                    item.retrieveMs(),item.selectMs(),item.generateMs());
            for (Attempt a : item.attempts()) {
                jdbc.update("""
                    INSERT INTO rag_attempt(tenant_id,slot,ordinal,role,outcome,elapsed_ms,first_ms,input_tokens,output_tokens)
                    VALUES (?,?,?,?,?,?,?,?,?)
                    """,tenant,slot,a.ordinal(),a.role(),a.outcome(),a.elapsedMs(),a.firstMs(),a.inputTokens(),a.outputTokens());
            }
        });
    }

    List<Item> recent(UUID tenant) {
        // A single MVCC snapshot covers both sides of every slot replacement.
        return jdbc.query("""
            SELECT o.*,a.ordinal,a.role,a.outcome AS attempt_outcome,a.elapsed_ms,a.first_ms,a.input_tokens,a.output_tokens
            FROM rag_observation o LEFT JOIN rag_attempt a ON a.tenant_id=o.tenant_id AND a.slot=o.slot
            WHERE o.tenant_id=? ORDER BY o.seq DESC,a.ordinal
            """, (ResultSetExtractor<List<Item>>) rs -> {
            List<Item> items = new ArrayList<>();
            while (rs.next()) {

                UUID id = rs.getObject("observation_id",UUID.class);
                var attempts = new ArrayList<Attempt>(2);
                if (!items.isEmpty() && items.getLast().observationId().equals(id)) {
                    attempts.addAll(items.removeLast().attempts());
                }
                var time = rs.getObject("finished_at",OffsetDateTime.class).toInstant();
                int ordinal = rs.getInt("ordinal");
                if (ordinal != 0) attempts.add(attempt(rs));
                Item item = new Item(id,time,rs.getString("outcome"),rs.getString("path"),rs.getString("mode"),
                        rs.getBoolean("cache_error"),rs.getBoolean("lexical_timeout"),rs.getBoolean("revision_changed"),
                        rs.getBoolean("rank_timeout"),rs.getObject("vector_n",Integer.class),rs.getObject("lexical_n",Integer.class),
                        rs.getObject("fused_n",Integer.class),rs.getObject("ranked_n",Integer.class),rs.getObject("sent_n",Integer.class),
                        rs.getLong("total_ms"),rs.getObject("cache_ms",Long.class),rs.getObject("embed_ms",Long.class),
                        rs.getObject("retrieve_ms",Long.class),rs.getObject("select_ms",Long.class),rs.getObject("generate_ms",Long.class),attempts);
                items.add(item);
            }
            return items;
        },tenant);
    }

    private static Attempt attempt(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new Attempt(rs.getInt("ordinal"),rs.getString("role"),rs.getString("attempt_outcome"),
                rs.getLong("elapsed_ms"),rs.getObject("first_ms",Long.class),rs.getObject("input_tokens",Integer.class),
                rs.getObject("output_tokens",Integer.class));
    }
}

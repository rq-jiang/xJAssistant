package com.acme.support.knowledge.retrieval;

import com.acme.support.access.AccessScope;
import com.acme.support.diagnostics.RagObservation;
import com.acme.support.knowledge.ingestion.EmbeddingProvider;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import static org.mockito.Mockito.*;
import static org.junit.jupiter.api.Assertions.*;

class ObservationTimeoutTest {
    @Test void unavailableLexicalChannelIsNotAnEmptyResult() {
        var jdbc=mock(JdbcTemplate.class);
        var tx=mock(PlatformTransactionManager.class);
        when(tx.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        var scope=new AccessScope(UUID.randomUUID(),UUID.randomUUID(),1,1,Set.of(UUID.randomUUID()));
        when(jdbc.queryForObject(anyString(),eq(Long.class),eq(scope.tenantId())))
            .thenReturn(1L);
        doThrow(new QueryTimeoutException("timeout")).when(jdbc).execute(startsWith("SET LOCAL"));
        var embeddings=mock(EmbeddingProvider.class);
        when(embeddings.dimensions()).thenReturn(1);
        var r=new KnowledgeRetriever(tx,mock(RetrievalMetrics.class),"ranked",6,1000,true,
                jdbc,embeddings,6,0.35);
        var obs=new RagObservation("ranked");
        r.search(new QueryPlanner.Plan("差旅",Set.of(),false,null),scope,new float[]{1},obs);
        var item=obs.finish("success");
        assertTrue(item.lexicalTimeout());
        assertNull(item.lexicalN());
        assertEquals(0,item.vectorN());
        assertNotNull(item.retrieveMs());
    }
}

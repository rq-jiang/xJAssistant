package com.acme.support.knowledge.generation;

import com.acme.support.domain.AnswerCitation;
import com.acme.support.access.AccessScope;
import com.acme.support.knowledge.cache.RagAnswerCache;
import com.acme.support.knowledge.retrieval.KnowledgeRetriever;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class RagAnswerProviderTest {
    private final AccessScope scope = new AccessScope(
            UUID.randomUUID(),UUID.randomUUID(),2,3,java.util.Set.of(UUID.randomUUID()));
    private final KnowledgeRetriever retriever = mock(KnowledgeRetriever.class);
    private final OllamaChatModel model = mock(OllamaChatModel.class);
    private final RagAnswerCache cache = mock(RagAnswerCache.class);
    private final RagAnswerProvider provider = new RagAnswerProvider(
            retriever, model, cache, mock(com.acme.support.knowledge.retrieval.RetrievalMetrics.class), new SimpleMeterRegistry());
    private final float[] vector = {1f};
    private final List<AnswerCitation> sources = List.of(
            new AnswerCitation(UUID.randomUUID(), "差旅制度", "审批", 0, "审批权限", 0.9));

    @ParameterizedTest
    @ValueSource(strings = {"1.5万元", "15万元", "１．５万元", "15元", "十五万", "壹万伍仟元", "￥", "金额限制",
            "人民币", "多少元", "多少钱", "限额", "第３条", "2026-12-20", "订单 A123", "١٥"})
    void bypassesBothLookupsAndStorageEvenWhenEvidenceExists(String question) {
        when(cache.isEnabled()).thenReturn(true);
        when(retriever.embedQuery(question)).thenReturn(vector);
        when(retriever.retrieve(question, scope, vector)).thenReturn(sources);
        when(model.stream(anyString(), anyList(), any())).thenReturn(new OllamaChatModel.Generation("本轮回答",true));

        var answer = provider.answer(question, List.of(), scope);

        assertEquals("本轮回答", answer.content());
        assertEquals(sources, answer.citations());
        verify(retriever).embedQuery(question);
        verify(cache, never()).findExact(any(), any(), any());
        verify(cache, never()).findSimilar(any(), any(), any());
        verify(cache, never()).store(any(), anyLong(), any(), any(), any(), any(), any());
    }

    @Test
    void normalQuestionUsesNewFingerprintForBothLookupsAndWrite() {
        String question = "报销需要什么材料？";
        when(cache.isEnabled()).thenReturn(true);
        when(model.cacheFingerprint(contains("numeric-bypass-v1"))).thenReturn("new");
        when(retriever.embedQuery(question)).thenReturn(vector);
        when(retriever.retrieve(question, scope, vector)).thenReturn(sources);
        when(model.stream(anyString(), anyList(), any())).thenReturn(new OllamaChatModel.Generation("回答",true));
        provider.stream(question, List.of(), scope, ignored -> {});
        verify(cache).findExact(scope, question, "new");
        verify(cache).findSimilar(scope, vector, "new");
        verify(cache).store(scope, 3L, question, vector, "new", "回答", sources);
    }

    @Test
    void exactHitNeedsNoInference() {
        String question = "如何报销？";
        when(cache.isEnabled()).thenReturn(true);
        when(model.cacheFingerprint(anyString())).thenReturn("new");
        when(cache.findExact(scope, question, "new")).thenReturn(Optional.of(
                new RagAnswerCache.CachedAnswer(UUID.randomUUID(), "缓存回答", sources)));
        assertEquals("缓存回答", provider.answer(question, List.of(), scope).content());
        verify(retriever, never()).embedQuery(any());
        verify(model, never()).stream(any(), any(), any());
    }

    @Test
    void historyBypassesCache() {
        String q = "还要谁审批？";
        when(retriever.embedQuery(q)).thenReturn(vector);
        when(retriever.retrieve(q, scope, vector)).thenReturn(sources);
        when(model.stream(anyString(), anyList(), any())).thenReturn(new OllamaChatModel.Generation("主管",true));
        var history = List.of(turn("怎么申请？"),turn(q));
        assertEquals("主管",provider.answer(q,history,scope).content());
        verifyNoInteractions(cache);
    }

    private com.acme.support.domain.ChatMessage turn(String text) {
        return new com.acme.support.domain.ChatMessage(UUID.randomUUID(),
                com.acme.support.domain.ChatMessage.Role.USER,text,java.time.Instant.now());
    }

    @Test
    void noEvidenceSkipsGenerationAndStorage() {
        when(cache.isEnabled()).thenReturn(true);
        when(model.cacheFingerprint(anyString())).thenReturn("new");
        when(retriever.embedQuery("宠物托管")).thenReturn(vector);
        var answer = provider.answer("宠物托管",List.of(),scope);
        assertEquals(List.of(),answer.citations());
        verify(retriever).retrieve("宠物托管",scope,vector);
        verify(model,never()).stream(any(),any(),any());
        verify(cache,never()).store(any(),anyLong(),any(),any(),any(),any(),any());
    }

    @Test
    void semanticHitUsesEmbeddingButSkipsRetrievalAndGeneration() {
        when(cache.isEnabled()).thenReturn(true);
        when(model.cacheFingerprint(anyString())).thenReturn("new");
        when(retriever.embedQuery("报销流程")).thenReturn(vector);
        when(cache.findSimilar(scope,vector,"new")).thenReturn(Optional.of(
                new RagAnswerCache.CachedAnswer(UUID.randomUUID(),"同义回答",sources)));
        var answer = provider.answer("报销流程",List.of(),scope);
        assertEquals("同义回答",answer.content());
        assertEquals(sources,answer.citations());
        verify(cache).findExact(scope,"报销流程","new");
        verify(retriever,never()).retrieve(any(),any(),any());
        verify(model,never()).stream(any(),any(),any());
        verify(cache,never()).store(any(),anyLong(),any(),any(),any(),any(),any());
    }

    @Test
    void emptyScopeSkipsCacheEmbeddingAndGeneration() {
        var denied=new AccessScope(scope.tenantId(),scope.userId(),3,3,java.util.Set.of());
        var output=new StringBuilder();
        var answer=provider.stream("需要什么材料？",List.of(),denied,output::append);
        assertEquals(List.of(),answer.citations());
        assertEquals(answer.content(),output.toString());
        verifyNoInteractions(retriever,cache,model);
    }

    @Test
    void scopeIsImmutableAndCanonicalAcrossGrantOrder() {
        var first=UUID.randomUUID();
        var second=UUID.randomUUID();
        var ids=new java.util.LinkedHashSet<>(List.of(first,second));
        var a=new AccessScope(scope.tenantId(),scope.userId(),2,3,ids);
        ids.clear();
        var b=new AccessScope(scope.tenantId(),UUID.randomUUID(),2,3,java.util.Set.of(second,first));
        assertEquals(2,a.libraries().size());
        assertEquals(a.fingerprint(),b.fingerprint());
        org.junit.jupiter.api.Assertions.assertNotEquals(scope.fingerprint(),a.fingerprint());
    }
}

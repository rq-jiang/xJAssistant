package com.acme.support.knowledge.retrieval;

import com.acme.support.domain.AnswerCitation;
import com.acme.support.domain.ChatMessage;
import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class RetrievalTest {
    private final AnswerCitation first=hit("POL-01 采购","采购申请需经理批准。");
    private final AnswerCitation second=hit("POL-02 费用","费用需财务签字。");
    private final AnswerCitation third=hit("POL-010 其他","无关。");

    private static AnswerCitation hit(String heading,String text) {
        return new AnswerCitation(UUID.randomUUID(),"DOC",heading,0,text,.8,UUID.randomUUID(),UUID.randomUUID(),null,"EXACT");
    }

    private EvidenceSelector.Selection select(String query,int max,int budget,long deadline) {
        return EvidenceSelector.select(QueryPlanner.plan(query,List.of()),List.of(third,first,second),
                List.of(second,first),max,budget,true,deadline).selection();
    }

    @Test void strictCodeBoundariesAndNormalization() {
        assertEquals(Set.of("POL-01"),QueryPlanner.codes("ＰＯＬ－０１ 中的规则？"));
        assertEquals(List.of(first.chunkId()),select("pol-01",6,1200,Long.MAX_VALUE).hits()
                .stream().map(AnswerCitation::chunkId).toList());
        assertTrue(select("pol-03",6,1200,Long.MAX_VALUE).hits().isEmpty());
    }

    @Test void incompleteOrOversizedSetsCannotBecomePartialAnswers() {
        for (var result:List.of(select("POL-01 POL-02",1,1200,Long.MAX_VALUE),
                select("POL-01 POL-07",6,1200,Long.MAX_VALUE),select("POL-01",6,2,Long.MAX_VALUE))) {
            assertTrue(result.insufficient());
            assertTrue(result.hits().isEmpty());
        }
    }

    @Test void timedOutRankingStillEnforcesExplicitCodesAndDeduplicates() {
        var result=select("POL-01 POL-02",6,1200,0);
        assertTrue(result.degraded());
        assertEquals(List.of(1,2),result.hits().stream().map(AnswerCitation::sourceNumber).toList());
        assertEquals(Set.of(first.chunkId(),second.chunkId()),new HashSet<>(result.hits().stream().map(AnswerCitation::chunkId).toList()));
    }

    @Test void followUpUsesOnlyReferencedTopicsAndPreservesOriginalQuestion() {
        var prior=new ChatMessage(UUID.randomUUID(),ChatMessage.Role.ASSISTANT,"参照 [1]",Instant.now(),List.of(first,second));
        var plan=QueryPlanner.plan("那由谁签字？",List.of(prior));
        assertTrue(plan.followUp());
        assertEquals(Set.of("POL-01"),plan.codes());
        assertFalse(QueryPlanner.plan("年假要提前多久申请？",List.of(prior)).followUp());
        assertNotNull(QueryPlanner.plan("那由谁签字？",List.of()).clarification());
        var both=new ChatMessage(UUID.randomUUID(),ChatMessage.Role.ASSISTANT,"对照 [1] [2]",Instant.now(),List.of(first,second));
        assertNotNull(QueryPlanner.plan("那由谁签字？",List.of(both)).clarification());
    }

    @Test void disallowContradictoryAmountAndNegativeConditions() {
        var conflicting=hit("金额","已审批的15万元由经理签字。");
        for (var q:List.of("1.5万元由谁签字？","未审批是否能签字？"))
            assertTrue(EvidenceSelector.select(QueryPlanner.plan(q,List.of()),List.of(conflicting),List.of(),
                    6,1200,true,Long.MAX_VALUE).selection().hits().isEmpty());
    }

    @Test void semanticFirstWithBodySupportBeatsIsolatedHeadingWord() {
        var device=hit("设备借用","借电脑要提交资产借用单");
        var procurement=hit("办公采购","采购需要审批");
        var decision=EvidenceSelector.select(QueryPlanner.plan("临时办公电脑要填哪张表？",List.of()),
                List.of(device,procurement),List.of(procurement,device),6,1200,true,Long.MAX_VALUE);
        assertEquals(device.chunkId(),decision.selection().hits().getFirst().chunkId());
    }

    private EvidenceSelector.Decision rank(String q,List<AnswerCitation> v,List<AnswerCitation> l,int budget) {
        return EvidenceSelector.select(QueryPlanner.plan(q,List.of()),v,l,6,budget,true,Long.MAX_VALUE);
    }

    @Test void aliasAndContinuousScoreRecoverSecondSemanticCandidate() {
        var wrong=hit("招待报销","由财务主管签字");
        var right=hit("差旅报销","由部门经理签字");
        var q="出差的费用报账要谁签名？";
        assertTrue(Relevance.terms(q).containsAll(List.of("出差","差旅","报销")));
        var r=rank(q,List.of(wrong,right),List.of(),1200);
        assertEquals(right,r.ranked().getFirst());
        assertEquals(List.of(right.chunkId()),r.selection().hits().stream().map(AnswerCitation::chunkId).toList());
        assertTrue(r.diagnostics().contains("no_coverage"));
        assertFalse(r.diagnostics().contains("部门经理"));
        assertEquals(.86,Relevance.score(Relevance.features(q),.8,1,1,.5),1e-10);
    }

    @Test void lexicalOnlyAndDifferentFieldsPerTopicMustBeCovered() {
        var leave=hit("年假","提前申请");
        var equipment=hit("设备借用","电脑归还地点为前台");
        var q="年假要提前多久，电脑归还地点在哪里？";
        var r=rank(q,List.of(leave),List.of(equipment),1200);
        assertEquals(2,r.selection().hits().size());
        assertTrue(rank(q,List.of(leave),List.of(),1200).selection().insufficient());
        assertTrue(rank(q,List.of(leave),List.of(equipment),100).selection().insufficient());
    }

    @Test void noTermsOrNearTiePreserveTwoUnlessTopicsConflict() {
        assertEquals(2,rank("相关事项",List.of(third,second),List.of(),1200).selection().hits().size());
        assertTrue(rank("相关事项",List.of(first,hit("培训","学习报告")),List.of(),1200).selection().insufficient());
        assertEquals(1,rank("相关事项",List.of(first,first),List.of(),1200).selection().hits().size());
    }

    @Test void shorterAlternativeCanCompleteCoverage() {
        var big=hit("年假","年假"+"规则".repeat(30));
        var small=hit("年假","年假");
        var pc=hit("电脑","电脑");
        int budget=EvidenceSelector.upperBound(EvidenceSelector.context(List.of(small,pc)));
        var result=rank("年假和电脑",List.of(big,small,pc),List.of(big),budget);
        assertEquals(2,result.selection().hits().size());
        assertTrue(result.selection().hits().stream().noneMatch(h->h.chunkId().equals(big.chunkId())));
    }
}

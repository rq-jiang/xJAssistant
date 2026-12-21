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
}

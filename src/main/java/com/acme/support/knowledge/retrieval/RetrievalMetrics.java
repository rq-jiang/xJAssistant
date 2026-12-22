package com.acme.support.knowledge.retrieval;

import com.acme.support.domain.AnswerCitation;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

@Component
public class RetrievalMetrics {
    private final MeterRegistry registry;
    private final boolean evaluation;
    public RetrievalMetrics(MeterRegistry registry, Environment env) {
        this.registry=registry;
        this.evaluation=env.matchesProfiles("synthetic-evaluation");
    }

    private String ids(List<AnswerCitation> list) {
        return list.stream().map(c->c.chunkId().toString()).collect(Collectors.joining(","));
    }

    public void candidates(List<AnswerCitation> vector,List<AnswerCitation> lexical,List<AnswerCitation> fused,
                           List<AnswerCitation> ranked,List<AnswerCitation> sent,String path) {
        registry.counter("rag.retrieval.requests","path",path).increment();
        registry.summary("rag.retrieval.sent").record(sent.size());
        if(evaluation) LoggerFactory.getLogger(getClass()).info(
                "RET_EVAL trace={} path={} vector={} lexical={} fused={} ranked={} sent={} end",
                MDC.get("traceId"),path,ids(vector),ids(lexical),ids(fused),ids(ranked),ids(sent));
    }

    public void breakdown(String details) {
        if(evaluation) LoggerFactory.getLogger(getClass()).info("RET_SCORE trace={} details={} end",MDC.get("traceId"),details);
    }

    public void generation(Integer count) {
        if(count!=null && count>0) registry.summary("rag.prompt.tokens").record(count);
        else registry.counter("rag.prompt.unknown").increment();
        LoggerFactory.getLogger(getClass()).info("RET_USAGE trace={} source=ollama promptTokens={}",
                MDC.get("traceId"),count==null || count<=0?"unknown":count);
    }

    public void input(String path,String system,String history,String query,String evidence) {
        registry.counter("rag.input.requests","path",path).increment();
        LoggerFactory.getLogger(getClass()).info(
                "RET_INPUT trace={} path={} generation={} unit=utf8_bytes system={} history={} query={} evidence={} end",
                MDC.get("traceId"),path,path.equals("generation")?1:0,EvidenceSelector.upperBound(system),
                EvidenceSelector.upperBound(history),EvidenceSelector.upperBound(query),EvidenceSelector.upperBound(evidence));
    }
}

package com.acme.support.knowledge.retrieval;

import com.acme.support.domain.AnswerCitation;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class EvidenceSelector {
    private EvidenceSelector() {}

    public record Selection(List<AnswerCitation> hits,boolean degraded,boolean insufficient) {}
    private record Candidate(AnswerCitation hit,double fusion,int overlap,Set<String> codes) {}
    private static final Pattern MONEY=Pattern.compile("(?<![0-9.])[0-9]+(?:\\.[0-9]+)?\\s*万?元");
    private static final Pattern NEGATIVE=Pattern.compile("(?:未|不|没有|未经)(?:获|经|通过)?审批");

    private static Set<String> amounts(String text) {
        return MONEY.matcher(text.replaceAll("(?<=\\.)\\s+(?=\\d)","")).results()
                .map(m->m.group().replaceAll("\\s","")).collect(Collectors.toSet());
    }

    public static String block(int number,AnswerCitation hit) {
        return "[%d] 文档：%s\n章节：%s\n内容：\n%s".formatted(number,hit.documentTitle(),
                hit.sectionPath()==null?"未标注":hit.sectionPath(),hit.excerpt());
    }

    public static String context(List<AnswerCitation> hits) {
        var blocks=new ArrayList<String>();
        for(int i=0;i<hits.size();i++) blocks.add(block(i+1,hits.get(i)));
        return String.join("\n\n",blocks);
    }

    // UTF-8 byte count bounds the text portion conservatively, not actual model usage.
    public static int upperBound(String text) {
        return text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }

    public static List<AnswerCitation> numbered(List<AnswerCitation> hits) {
        var out=new ArrayList<AnswerCitation>();
        for (var hit:hits) out.add(hit.located(out.size()+1,"EXACT"));
        return List.copyOf(out);
    }

    public record Decision(List<AnswerCitation> fused,List<AnswerCitation> ranked,Selection selection) {}

    public static Decision select(QueryPlanner.Plan plan,List<AnswerCitation> vector,List<AnswerCitation> lexical,
                                  int max,int budget,boolean rerank,long deadline) {
        Map<UUID,Double> scores=new HashMap<>();
        Map<UUID,AnswerCitation> unique=new HashMap<>();
        for (var channel:List.of(vector,lexical)) {
            for(int i=0;i<channel.size();i++) {
                var hit=channel.get(i);
                unique.putIfAbsent(hit.chunkId(),hit);
                scores.merge(hit.chunkId(),1.0/(61+i),Double::sum);
            }
        }
        var terms=QueryPlanner.terms(plan.query());
        var amounts=amounts(plan.query());
        var candidates=new ArrayList<Candidate>();
        for(var hit:unique.values()) {
            String heading=QueryPlanner.normalize(hit.documentTitle()+" "+Objects.toString(hit.sectionPath(),""));
            String body=QueryPlanner.normalize(hit.excerpt());
            String text=heading+" "+body;
            var codes=QueryPlanner.codes(text);
            codes.retainAll(plan.codes());
            if (!plan.codes().isEmpty() && codes.isEmpty()) continue;
            var values=amounts(body);
            if (!amounts.isEmpty() && !values.isEmpty() && Collections.disjoint(amounts,values)) continue;
            if (NEGATIVE.matcher(plan.query()).find() && body.contains("已审批") && !NEGATIVE.matcher(body).find()) continue;
            int overlap=0;
            for (var term:terms) overlap+=heading.contains(term)?3:body.contains(term)?2:0;
            // A single generic heading match must not outweigh a semantic first hit with body support.
            if (!vector.isEmpty() && vector.getFirst().chunkId().equals(hit.chunkId())) overlap+=2;
            candidates.add(new Candidate(hit,scores.get(hit.chunkId()),overlap,codes));
        }
        candidates.sort(Comparator.comparingDouble(Candidate::fusion).reversed().thenComparing(c->c.hit.chunkId()));
        var fused=candidates.stream().map(Candidate::hit).toList();
        boolean timeout=rerank && System.nanoTime()>deadline;
        if(rerank && !timeout) {
            candidates.sort(Comparator.comparingInt(Candidate::overlap).reversed());
            timeout=System.nanoTime()>deadline;
            if(timeout) candidates.sort(Comparator.comparingDouble(Candidate::fusion).reversed().thenComparing(c->c.hit.chunkId()));
        }
        var ranked=candidates.stream().map(Candidate::hit).toList();
        List<AnswerCitation> selected=new ArrayList<>();
        Set<String> needed=new HashSet<>(plan.codes());
        Set<String> seen=new HashSet<>();
        int peak=candidates.stream().mapToInt(Candidate::overlap).max().orElse(0);
        for (var c:candidates) {
            if (!plan.codes().isEmpty() && Collections.disjoint(c.codes,needed)) continue;
            if (plan.codes().isEmpty() && rerank) {
                if (peak>0 && (c.overlap==0 || c.overlap*2<peak)) continue;
                if (peak==0 && !selected.isEmpty()) break;
            }
            if (!seen.add(c.hit.excerpt().strip()) && c.codes.isEmpty()) continue;
            if (selected.size()==max) break;
            var proposed=new ArrayList<>(selected);
            proposed.add(c.hit);
            if (upperBound(context(proposed))>budget) {
                if (selected.isEmpty() || !needed.isEmpty()) return new Decision(fused,ranked,new Selection(List.of(),timeout,true));
                continue;
            }
            selected.add(c.hit);
            needed.removeAll(c.codes);
        }
        boolean partial=!selected.isEmpty() && !needed.isEmpty();
        return new Decision(fused,ranked,new Selection(partial?List.of():numbered(selected),timeout,partial));
    }
}

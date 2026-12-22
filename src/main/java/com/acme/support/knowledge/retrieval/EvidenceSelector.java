package com.acme.support.knowledge.retrieval;

import com.acme.support.domain.AnswerCitation;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class EvidenceSelector {
    private EvidenceSelector() {}

    public record Selection(List<AnswerCitation> hits,boolean degraded,boolean insufficient) {}
    private record Candidate(AnswerCitation hit,double fusion,double score,Set<String> coverage,Relevance.Features features) {}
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

    public record Decision(List<AnswerCitation> fused,List<AnswerCitation> ranked,Selection selection,String diagnostics) {}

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
        var query=Relevance.features(plan.query());
        var parts=Arrays.stream(plan.query().split("[，,；;？?]|以及|并且"))
                .map(Relevance::features).filter(f->!f.topics().isEmpty()).toList();
        var required=plan.codes().isEmpty()?query.topics():plan.codes();
        Map<UUID,Double> semantic=new HashMap<>();
        for(var h:vector) semantic.put(h.chunkId(),Math.clamp(h.score(),0,1));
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
            var features=Relevance.features(text);
            double v=semantic.getOrDefault(hit.chunkId(),0.0);
            double t=Relevance.fraction(query.topics(),features.topics());
            double a=Relevance.fraction(query.actions(),features.actions());
            double f=scores.get(hit.chunkId());
            double score=Relevance.score(query,v,t,a,f*61/2);
            Set<String> coverage=new TreeSet<>(codes);
            if(plan.codes().isEmpty()) {
                for(String topic:query.topics()) {
                    if(!features.topics().contains(topic)) continue;
                    boolean complete=parts.size()>1
                            ?parts.stream().filter(p->p.topics().contains(topic)).allMatch(p->features.actions().containsAll(p.actions()))
                            :features.actions().containsAll(query.actions());
                    if(complete) coverage.add(topic);
                }
            }
            candidates.add(new Candidate(hit,f,score,coverage,features));
        }
        candidates.sort(Comparator.comparingDouble(Candidate::fusion).reversed().thenComparing(c->c.hit.chunkId()));
        var fused=candidates.stream().map(Candidate::hit).toList();
        boolean timeout=rerank && System.nanoTime()>deadline;
        if(rerank && !timeout) {
            candidates.sort(Comparator.comparingDouble(Candidate::score).reversed());
            timeout=System.nanoTime()>deadline;
            if(timeout) candidates.sort(Comparator.comparingDouble(Candidate::fusion).reversed().thenComparing(c->c.hit.chunkId()));
        }
        var ranked=candidates.stream().map(Candidate::hit).toList();
        List<AnswerCitation> selected=new ArrayList<>();
        boolean insufficient=false;
        if (!required.isEmpty() && !candidates.isEmpty()) {
            var remaining=new TreeSet<>(required);
            while(!remaining.isEmpty() && selected.size()<max) {
                Candidate best=null;
                int gain=0;
                for(var c:candidates) {
                    int n=(int)c.coverage.stream().filter(remaining::contains).count();
                    if(n>gain && fits(selected,c.hit,budget)) { best=c; gain=n; }
                }
                if(best==null) break;
                selected.add(best.hit);
                remaining.removeAll(best.coverage);
            }
            if(!remaining.isEmpty()) {
                selected.clear();
                insufficient=!alternative(candidates,0,required,selected,max,budget,deadline);
            }
            // Remove redundant coverage, keeping the higher-ranked choices.
            for(int i=selected.size()-1;i>=0;i--) {
                var other=new HashSet<>(selected);
                other.remove(selected.get(i));
                var missing=new HashSet<>(required);
                for(var c:candidates) if(other.contains(c.hit)) missing.removeAll(c.coverage);
                if(missing.isEmpty()) selected.remove(i);
            }
            selected.sort(Comparator.comparingInt(ranked::indexOf));
        } else if(!candidates.isEmpty()) {
            var first=candidates.getFirst();
            boolean close=candidates.size()>1 && first.score-candidates.get(1).score<=.08;
            boolean uncertain=close || lexical.isEmpty();
            if(uncertain && candidates.size()>1 && !first.features.topics().isEmpty()
                    && !candidates.get(1).features.topics().isEmpty()
                    && Collections.disjoint(first.features.topics(),candidates.get(1).features.topics())) {
                insufficient=true;
            } else {
                Set<String> seen=new HashSet<>();
                for(var c:candidates) {
                    if(selected.size()>=Math.min(max,uncertain?2:1)) break;
                    if(seen.add(c.hit.excerpt().strip()) && fits(selected,c.hit,budget)) selected.add(c.hit);
                }
                insufficient=selected.isEmpty();
            }
        }
        return new Decision(fused,ranked,new Selection(insufficient?List.of():numbered(selected),timeout,insufficient),
                diagnostics(candidates,semantic,query,selected,insufficient));
    }

    private static String diagnostics(List<Candidate> candidates,Map<UUID,Double> semantic,
            Relevance.Features query,List<AnswerCitation> selected,boolean insufficient) {
        var log=new StringJoiner(",");
        for(var c:candidates) {
            String reason=insufficient?"incomplete":selected.contains(c.hit)?"sent":
                    c.coverage.isEmpty()?"no_coverage":"redundant";
            log.add(c.hit.chunkId()+":"+semantic.getOrDefault(c.hit.chunkId(),0.0)+":"+
                    Relevance.fraction(query.topics(),c.features.topics())+":"+
                    Relevance.fraction(query.actions(),c.features.actions())+":"+c.fusion*61/2+":"+
                    c.score+":"+c.coverage.size()+":"+reason);
        }
        return log.toString();
    }

    private static boolean fits(List<AnswerCitation> selected,AnswerCitation extra,int budget) {
        var proposed=new ArrayList<>(selected);
        proposed.add(extra);
        return upperBound(context(proposed))<=budget;
    }

    // Only used when greedy coverage fails. Never return a partial set on timeout.
    private static boolean alternative(List<Candidate> candidates,int start,Set<String> missing,
            List<AnswerCitation> chosen,int max,int budget,long deadline) {
        if(missing.isEmpty()) return true;
        if(chosen.size()==max || System.nanoTime()>deadline) return false;
        for(int i=start;i<candidates.size();i++) {
            var c=candidates.get(i);
            if(Collections.disjoint(c.coverage,missing)||!fits(chosen,c.hit,budget)) continue;
            var left=new HashSet<>(missing);
            left.removeAll(c.coverage);
            chosen.add(c.hit);
            if(alternative(candidates,i+1,left,chosen,max,budget,deadline)) return true;
            chosen.removeLast();
        }
        return false;
    }
}

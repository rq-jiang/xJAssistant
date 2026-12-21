package com.acme.support.knowledge.retrieval;

import com.acme.support.domain.ChatMessage;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Only accepts messages already projected by HistoryAccess. */
public final class QueryPlanner {
    private QueryPlanner() {}
    public record Plan(String query,Set<String> codes,boolean followUp,String clarification) {}
    private static final Pattern CODE=Pattern.compile("(?<![A-Z0-9_-])[A-Z]{1,12}-[0-9]{1,12}(?![A-Z0-9_-])");
    private static final Pattern FOLLOW=Pattern.compile(
            "^(那|这个|那个|它|该项|上述|前者|后者|如果|还要|用完|在哪|交给|谁来|谁负责|什么时候|多久|要提前|截止|再说|继续|需要谁|由谁|如何办理|怎么办|怎么申请|还需|去哪里)");
    private static final Pattern SWITCH=Pattern.compile("^(换个话题|另外|另一个问题|再问|请问)");
    private static final Set<String> GENERIC=Set.of("什么","哪些","需要","时候","哪里","如何","多久","多少","怎么","可以","能否","是否","提交","办理","申请","材料","问题","要求","谁来","负责","谁签","签字","由谁","时候的");

    public static String normalize(String text) {
        return Normalizer.normalize(text,Normalizer.Form.NFKC).toUpperCase(Locale.ROOT)
                .replaceAll("[‐‑‒–—−]","-").replaceAll("(?<=[A-Z])\\s*-\\s*(?=[0-9])","-");
    }

    static Set<String> codes(String text) {
        Set<String> result=new LinkedHashSet<>();
        CODE.matcher(normalize(text)).results().forEach(m->result.add(m.group()));
        return result;
    }

    static List<String> terms(String text) {
        var terms=new LinkedHashSet<String>();
        var words=Pattern.compile("[\\p{IsHan}]+|[A-Z0-9]+(?:[.-][A-Z0-9]+)*").matcher(normalize(text));
        while(words.find() && terms.size()<32) {
            String word=words.group();
            if (!Character.isIdeographic(word.codePointAt(0))) terms.add(word);
            else for (int i=0;i+1<word.length() && terms.size()<32;i++) {
                String pair=word.substring(i,i+2);
                if (!GENERIC.contains(pair)) terms.add(pair);
            }
        }
        return List.copyOf(terms);
    }

    public static Plan plan(String question,List<ChatMessage> history) {
        String q=normalize(question.strip());
        var explicit=codes(q);
        if (!explicit.isEmpty() || SWITCH.matcher(q).find() || !FOLLOW.matcher(q).find() || q.length()>28)
            return new Plan(q,explicit,false,null);
        // A concrete new subject overrides a leading conversational particle.
        String rest=FOLLOW.matcher(q).replaceFirst("");
        if (rest.matches(".*[一-龥]{2,}(报销|申请|借用|采购|制度|培训|标准|年假|住宿|差旅|电脑|补贴).*")
                || rest.matches("^(年假|差旅|电脑|采购|培训|住宿|报销|招待|设备).*"))
            return new Plan(q,explicit,false,null);

        Set<String> topics=new LinkedHashSet<>();
        for (int i=history.size()-1;i>=Math.max(0,history.size()-8);i--) {
            var message=history.get(i);
            if (message.failureCode()!=null || message.role()!=ChatMessage.Role.ASSISTANT) continue;
            var candidates=message.citations();
            if (candidates.isEmpty()) break;
            var refs=Pattern.compile("\\[([1-9][0-9]{0,5})\\]").matcher(message.content());
            while(refs.find()) {
                int n=Integer.parseInt(refs.group(1));
                if(n<=candidates.size()) {
                    var hit=candidates.get(n-1);
                    topics.add(hit.sectionPath()==null?hit.documentTitle():hit.sectionPath());
                }
            }
            if (topics.isEmpty() && candidates.size()==1) {
                var hit=candidates.getFirst();
                topics.add(hit.sectionPath()==null?hit.documentTitle():hit.sectionPath());
            }
            break;
        }
        if (topics.size()!=1) {
            String prompt=topics.isEmpty()?"请补充您要咨询的制度或事项。":
                    "请明确您要咨询哪一项："+String.join("、",topics.stream().limit(4).toList())+"？";
            return new Plan(q,Set.of(),true,prompt);
        }
        String query=topics.iterator().next()+" "+q;
        return new Plan(query,codes(query),true,null);
    }
}

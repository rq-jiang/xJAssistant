package com.acme.support.knowledge.retrieval;

import java.util.*;

/** Domain concepts are internal features. Never rewrite the user's prompt or stored text. */
final class Relevance {
    static final String VERSION="r2-v1-.45-.30-.15-.10-gap08";
    private static final Map<String,String> ALIASES=aliases();
    private static Map<String,String> aliases() {
        Map<String,String> map=new TreeMap<>(Comparator.comparingInt(String::length).reversed().thenComparing(String::compareTo));
        for(String group:List.of("差旅 出差 公干","招待 接待访客 接待 请客","报销 报账","签字 签名",
                "年假 年休假","归还 用完交到 还到 送回","借用 领用 借电脑","采购 购买",
                "培训 培训课","学习报告 总结","审批 批准","材料 凭据 凭证","提交 递交"))
            for(String alias:group.split(" ")) map.put(alias,group.split(" ")[0]);
        return map;
    }
    static String canonical(String text) {
        var out=new StringBuilder();
        for(int i=0;i<text.length();) {
            String match=null;
            for(String alias:ALIASES.keySet()) {
                if(alias.equals("总结")&&!text.contains("培训")) continue;
                if(alias.equals("还到")&&!text.contains("电脑")) continue;
                if(text.startsWith(alias,i)){ match=alias; break; }
            }
            if(match==null) out.append(text.charAt(i++));
            else {
                out.append(match.equals("借电脑")?"借用电脑":ALIASES.get(match));
                i+=match.length();
            }
        }
        return out.toString();
    }
    static List<String> terms(String query) {
        Set<String> words=new LinkedHashSet<>(QueryPlanner.terms(query));
        words.addAll(QueryPlanner.terms(canonical(query)));
        return words.stream().limit(32).toList();
    }
    record Features(Set<String> topics,Set<String> actions) {}
    static Features features(String text) {
        String s=canonical(text);
        Set<String> topics=new TreeSet<>(),actions=new TreeSet<>();
        for(String t:List.of("差旅","招待","年假","采购","培训","住宿"))
            if(s.contains(t)) topics.add(t);
        if(s.contains("电脑")||s.contains("设备借用")) topics.add("设备");
        for(String a:List.of("签字","报销","审批","归还","初审","紧急","学习报告","系统","借用"))
            if(s.contains(a)) actions.add(a);
        if(s.matches("(?s).*(材料|发票|提交什么|哪张表|哪张单|借用单|单据|哪些文件).*")) actions.add("材料");
        if(s.matches("(?s).*(提前|多久|时间内|几日|几天|截止|日内|提早).*")) actions.add("期限");
        if(s.contains("住宿")) topics.remove("差旅");
        return new Features(topics,actions);
    }
    static double fraction(Set<String> required,Set<String> available) {
        return required.isEmpty()?0:required.stream().filter(available::contains).count()/(double)required.size();
    }
    static double score(Features query,double v,double t,double a,double r) {
        double weight=.55+(query.topics.isEmpty()?0:.30)+(query.actions.isEmpty()?0:.15);
        return (.45*v+.30*t+.15*a+.10*r)/weight;
    }
    private Relevance() {}
}

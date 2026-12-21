package com.acme.support.api;

import com.acme.support.domain.AnswerCitation;
import java.util.*;
import java.util.regex.Pattern;

/** Apply only to the authorized response, never to cached or persisted evidence. */
record CitationProjection(List<AnswerCitation> items, boolean invalid) {
    private static final Pattern NUMBER=Pattern.compile("\\[([+-]?[0-9]+)\\]");

    static CitationProjection from(String text,List<AnswerCitation> sources) {
        var refs=NUMBER.matcher(text);
        Map<Integer,AnswerCitation> selected=new TreeMap<>();
        boolean invalid=false;
        while (refs.find()) {
            int n;
            try { n=Integer.parseInt(refs.group(1)); }
            catch (NumberFormatException ex) { invalid=true; continue; }
            if (n<1 || n>sources.size() || !Integer.toString(n).equals(refs.group(1))) {
                invalid=true;
                continue;
            }
            var source=sources.get(n-1);
            if (source.sourceNumber()!=null && source.sourceNumber()!=n) {
                invalid=true;
                continue;
            }
            selected.put(n,source.located(n,source.locationStatus()==null?"LEGACY":source.locationStatus()));
        }
        return new CitationProjection(List.copyOf(selected.values()),invalid);
    }
}

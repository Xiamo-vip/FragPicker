package com.fragpicker.knowledge.claim;

import java.util.*;

/** Extractive viewpoint, not a truth verdict. Coordinates must resolve to actual owned direct evidence. */
public record ClaimContent(String topic,String conclusion,List<String> conditions,List<String> examples,
        String sourceKind,long sourceOrdinal,String quote) {
    public ClaimContent {
        topic=text(topic,160,false);quote=text(quote,500,true);conclusion=text(conclusion,500,true);
        if(!Set.of("TRANSCRIPT","OCR").contains(sourceKind) || sourceOrdinal<0 || !quote.contains(conclusion))throw new IllegalArgumentException("Invalid claim evidence");
        conditions=parts(conditions,quote);examples=parts(examples,quote);
    }
    private static List<String> parts(List<String> list,String quote){
        if(list==null || list.size()>4)throw new IllegalArgumentException("Invalid claim parts");
        var result=list.stream().map(s->text(s,200,true)).toList();
        if(result.stream().distinct().count()!=result.size() || result.stream().anyMatch(s->!quote.contains(s)))throw new IllegalArgumentException("Claim parts must be quoted evidence");
        return result;
    }
    public static String text(String value,int max,boolean multiline){
        if(value==null)throw new IllegalArgumentException("Missing claim text");String s=value.strip();
        if(s.isEmpty() || s.codePointCount(0,s.length())>max || s.codePoints().anyMatch(c->Character.isISOControl(c) && !(multiline && (c=='\n' || c=='\r' || c=='\t'))))
            throw new IllegalArgumentException("Invalid claim text");return s;
    }
    @Override public String toString(){return "ClaimContent[REDACTED]";}
}

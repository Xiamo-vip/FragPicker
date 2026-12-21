package com.fragpicker.knowledge.claim;

import java.util.*;

/** Model assessments are candidates, never factual error verdicts or mastery estimates. */
public final class ClaimComparison {
    private ClaimComparison() {}
    public enum Kind { AGREEMENT, COMPLEMENTARY, APPARENT_CONFLICT, DIRECT_CONFLICT, INSUFFICIENT }
    public record Prior(long id,long revision,long fragmentId,ClaimContent content,String sourceHash) {
        public Prior {
            if(id<1 || revision<1 || fragmentId<1 || content==null || sourceHash==null || !sourceHash.matches("[a-f0-9]{64}"))
                throw new IllegalArgumentException("Invalid prior claim");
        }
        @Override public String toString(){return "PriorClaim[id="+id+"]";}
    }
    public record Context(List<Prior> items,String retrieval) {
        public Context {
            if(items==null || items.size()>8 || items.stream().anyMatch(Objects::isNull)
                || items.stream().map(Prior::id).distinct().count()!=items.size()
                || !Set.of("HYBRID","RECENT_LEXICAL_FALLBACK","EMPTY","SEARCH_UNAVAILABLE","NOT_REQUESTED").contains(retrieval))
                throw new IllegalArgumentException("Invalid comparison context");
            items=List.copyOf(items);
        }
        public static Context none(){return new Context(List.of(),"NOT_REQUESTED");}
        public List<Map<String,Object>> prompt(){return items.stream().map(p->Map.<String,Object>of("id",p.id(),"revision",p.revision(),"content",p.content())).toList();}
        @Override public String toString(){return "ClaimComparisonContext[count="+items.size()+", retrieval="+retrieval+"]";}
    }
    public record Candidate(int newClaimIndex,long priorClaimId,Kind kind,String explanation,String newQuote,String priorQuote) {
        public Candidate {
            if(newClaimIndex<0 || newClaimIndex>7 || priorClaimId<1 || kind==null)throw new IllegalArgumentException("Invalid claim comparison");
            explanation=ClaimContent.text(explanation,600,true);newQuote=ClaimContent.text(newQuote,500,true);priorQuote=ClaimContent.text(priorQuote,500,true);
        }
        @Override public String toString(){return "ClaimComparisonCandidate[REDACTED]";}
    }
    public static void validate(List<ClaimContent> fresh,List<Candidate> relations,Context prior){
        if(relations==null)return;
        if(relations.size()>8 || relations.stream().anyMatch(Objects::isNull)
            || relations.stream().map(c->c.newClaimIndex()+":"+c.priorClaimId()).distinct().count()!=relations.size())throw new IllegalArgumentException("Invalid comparison collection");
        for(var c:relations){
            if(c.newClaimIndex()>=fresh.size() || !fresh.get(c.newClaimIndex()).quote().contains(c.newQuote()))throw new IllegalArgumentException("Invalid new evidence");
            if(prior!=null && prior.items().stream().noneMatch(p->p.id()==c.priorClaimId() && p.content().quote().contains(c.priorQuote())))
                throw new IllegalArgumentException("Prior evidence outside supplied context");
        }
    }
}

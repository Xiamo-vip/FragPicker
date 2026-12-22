package com.fragpicker.knowledge.claim;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.knowledge.*;
import com.fragpicker.knowledge.search.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
public class ClaimRelationStore {
    public record Basis(long claimId,long claimRevision,ClaimContent content,long startMs,long endMs,String sourceHash,String quote){
        @Override public String toString(){return "ComparisonBasis[claimId="+claimId+"]";}
    }
    private final ClaimRelationMapper data;private final ClaimMapper claims;private final ClaimStore store;private final SearchService search;private final ObjectMapper json;
    private final org.springframework.transaction.support.TransactionTemplate snapshots;
    public ClaimRelationStore(ClaimRelationMapper data,ClaimMapper claims,ClaimStore store,SearchService search,ObjectMapper json,org.springframework.transaction.PlatformTransactionManager manager){
        this.data=data;this.claims=claims;this.store=store;this.search=search;this.json=json;
        snapshots=new org.springframework.transaction.support.TransactionTemplate(manager);snapshots.setReadOnly(true);snapshots.setIsolationLevel(org.springframework.transaction.TransactionDefinition.ISOLATION_REPEATABLE_READ);snapshots.setTimeout(10);
    }
    private static Set<String> tokens(String value){
        String text=java.text.Normalizer.normalize(value,java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);var result=new HashSet<String>();
        for(String word:text.split("[^\\p{L}\\p{N}]+"))if(!word.isEmpty()){
            result.add(word);int[] cp=word.codePoints().toArray();for(int i=0;i+1<cp.length;i++)result.add(new String(cp,i,2));
        }return result;
    }
    private static int overlap(Set<String> query,ClaimContent c){var terms=tokens(c.topic()+" "+c.conclusion()+" "+c.quote());terms.retainAll(query);return terms.size();}
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public ClaimComparison.Context context(long owner,long video,KnowledgeSource source){
        if(claims.video(owner,video)==null)throw new IllegalStateException("Missing comparison source");
        String query=(Objects.toString(source.title(),"")+" "+Objects.toString(source.summary(),"")).replaceAll("\\p{Cntrl}"," ").strip();
        if(query.isEmpty())return new ClaimComparison.Context(List.of(),"EMPTY");
        if(query.codePointCount(0,query.length())>256)query=query.substring(0,query.offsetByCodePoints(0,256));
        String retrieval="HYBRID";List<Long> videos;
        try{videos=search.hybridSegments(owner,new SearchRequest(query,null,null,null,null,null,12),1).items().stream().map(SearchResponse.Hit::fragmentId).filter(id->id!=video).distinct().toList();}
        catch(com.fragpicker.common.api.ApiException unavailable){videos=List.of();retrieval="SEARCH_UNAVAILABLE";}
        boolean fallback=videos.isEmpty();if(fallback && retrieval.equals("HYBRID"))retrieval="RECENT_LEXICAL_FALLBACK";
        var selectedVideos=videos;var method=retrieval;var terms=tokens(query);
        return snapshots.execute(transaction->select(owner,video,selectedVideos,terms,fallback,method));
    }
    private ClaimComparison.Context select(long owner,long video,List<Long> videos,Set<String> terms,boolean fallback,String retrieval){
        if(claims.video(owner,video)==null)throw new IllegalStateException("Missing comparison source");
        var ranked=new ArrayList<ClaimComparison.Prior>();
        for(var row:data.candidates(owner,video,videos)){
            var current=claims.sourceWindow(owner,row.fragmentId(),row.sourceKind(),row.sourceOrdinal(),row.evidenceQuote());
            var c=store.decode(row.fieldsJson());
            if(store.current(row,current) && (!fallback || overlap(terms,c)>0))ranked.add(new ClaimComparison.Prior(row.id(),row.revision(),row.fragmentId(),c,row.sourceHash()));
        }
        ranked.sort(Comparator.<ClaimComparison.Prior>comparingInt(p->overlap(terms,p.content())).reversed().thenComparing(Comparator.comparingLong(ClaimComparison.Prior::id).reversed()));
        var perVideo=new HashMap<Long,Integer>();var chosen=new ArrayList<ClaimComparison.Prior>();
        for(var row:ranked)if(perVideo.merge(row.fragmentId(),1,Integer::sum)<=2 && chosen.size()<8)chosen.add(row);
        return new ClaimComparison.Context(chosen,chosen.isEmpty() && !retrieval.equals("SEARCH_UNAVAILABLE")?"EMPTY":retrieval);
    }
    public Basis basis(ClaimMapper.Row row,String quote){return new Basis(row.id(),row.revision(),store.decode(row.fieldsJson()),row.startMs(),row.endMs(),row.sourceHash(),quote);}
    public String encode(Basis b){try{return json.writeValueAsString(b);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid comparison basis");}}
    public Basis decode(String text){try{return json.readValue(text,Basis.class);}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Invalid comparison basis");}}
    public boolean current(ClaimMapper.Row row,Basis basis){return row!=null && !row.hidden() && row.id()==basis.claimId() && row.revision()==basis.claimRevision()
        && row.sourceHash().equals(basis.sourceHash()) && row.startMs()==basis.startMs() && row.endMs()==basis.endMs()
        && store.current(row,claims.sourceWindow(row.userId(),row.fragmentId(),row.sourceKind(),row.sourceOrdinal(),row.evidenceQuote()));}
    public record Applied(long id,String disposition){}
    @Transactional(propagation=Propagation.MANDATORY)
    public List<Applied> projectSelected(long owner,List<com.fragpicker.knowledge.claim.compare.ClaimPairComparer.Assessment> assessments,Map<Long,ClaimMapper.Row> selected,String model){
        if(!store.lockOwner(owner))throw new IllegalStateException("Missing comparison owner");var applied=new ArrayList<Applied>();
        for(var assessment:assessments){
            var left=selected.get(assessment.claimA());var right=selected.get(assessment.claimB());
            if(left==null || right==null || left.userId()!=owner || right.userId()!=owner || left.id()>=right.id() || left.fragmentId()==right.fragmentId())throw new IllegalArgumentException("Invalid selected pair");
            var a=basis(left,assessment.quoteA());var b=basis(right,assessment.quoteB());var existing=data.pair(owner,left.id(),right.id());String disposition;
            if(existing==null){data.insert(owner,left.id(),right.id(),encode(a),encode(b),assessment.kind().name(),assessment.explanation(),model);disposition="CREATED";}
            else if(existing.userModified())disposition="RETAINED_USER_CHOICE";
            else if(decode(existing.basisA()).equals(a) && decode(existing.basisB()).equals(b) && existing.kind().equals(assessment.kind().name()) && existing.explanation().equals(assessment.explanation()) && existing.model().equals(model) && existing.algorithmVersion().equals(com.fragpicker.knowledge.claim.compare.ClaimPairComparer.VERSION))disposition="RETAINED";
            else{if(data.refresh(owner,existing.id(),encode(a),encode(b),assessment.kind().name(),assessment.explanation(),model)!=1)throw new IllegalStateException("Selected comparison refresh lost");disposition="REFRESHED";}
            if(disposition.equals("CREATED") || disposition.equals("REFRESHED"))
                if(data.selectedVersion(owner,left.id(),right.id(),com.fragpicker.knowledge.claim.compare.ClaimPairComparer.VERSION)!=1)throw new IllegalStateException("Selected comparison version lost");
            applied.add(new Applied(data.pair(owner,left.id(),right.id()).id(),disposition));
        }return List.copyOf(applied);
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void project(long owner,long video,EnrichmentResult.ClaimExtraction extraction,ClaimComparison.Context supplied,String model){
        if(extraction==null || extraction.relations()==null)return;
        if(!store.lockOwner(owner))throw new IllegalStateException("Missing comparison owner");
        ClaimComparison.validate(extraction.items(),extraction.relations(),supplied);
        int created=0,refreshed=0,retained=0,stale=0;
        for(var candidate:extraction.relations()){
            var prior=supplied.items().stream().filter(p->p.id()==candidate.priorClaimId()).findFirst().orElseThrow();
            var old=claims.get(owner,prior.id());var fresh=claims.byKey(owner,video,store.key(extraction.items().get(candidate.newClaimIndex())));
            if(old==null || fresh==null || old.fragmentId()==video || old.fragmentId()!=prior.fragmentId() || old.revision()!=prior.revision()
                || !old.sourceHash().equals(prior.sourceHash()) || !store.decode(old.fieldsJson()).equals(prior.content()) || old.hidden() || fresh.hidden()
                || !store.decode(fresh.fieldsJson()).equals(extraction.items().get(candidate.newClaimIndex()))
                || !store.current(old,claims.sourceWindow(owner,old.fragmentId(),old.sourceKind(),old.sourceOrdinal(),old.evidenceQuote()))
                || !store.current(fresh,claims.sourceWindow(owner,video,fresh.sourceKind(),fresh.sourceOrdinal(),fresh.evidenceQuote()))){stale++;continue;}
            var a=fresh.id()<old.id()?basis(fresh,candidate.newQuote()):basis(old,candidate.priorQuote());
            var b=fresh.id()<old.id()?basis(old,candidate.priorQuote()):basis(fresh,candidate.newQuote());
            var existing=data.pair(owner,a.claimId(),b.claimId());
            if(existing!=null && (existing.userModified() || decode(existing.basisA()).equals(a) && decode(existing.basisB()).equals(b))){retained++;continue;}
            if(existing==null){data.insert(owner,a.claimId(),b.claimId(),encode(a),encode(b),candidate.kind().name(),candidate.explanation(),model);created++;}
            else{if(data.refresh(owner,existing.id(),encode(a),encode(b),candidate.kind().name(),candidate.explanation(),model)!=1)throw new IllegalStateException("Comparison refresh lost");refreshed++;}
        }
        String metadata=store.encode(Map.of("version","SEMANTIC_CANDIDATE_V1","retrieval",supplied.retrieval(),"priorCandidates",supplied.items().size(),"notExhaustive",true,
            "assessments",extraction.relations().size(),"created",created,"refreshed",refreshed,"retained",retained,"staleInputsSkipped",stale));
        if(data.metadata(owner,video,metadata)!=1)throw new IllegalStateException("Missing comparison metadata");
    }
}

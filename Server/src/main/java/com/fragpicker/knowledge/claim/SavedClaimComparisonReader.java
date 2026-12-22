package com.fragpicker.knowledge.claim;

import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import com.fragpicker.knowledge.index.UnicodeChunker;
import com.fragpicker.knowledge.search.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** One owned read snapshot, no task/enrichment/model gateway or write dependency. */
@Service
@Profile("database")
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=15)
public class SavedClaimComparisonReader {
    public record Source(long claimId,long segmentId,long videoId,String title,String author,ClaimContent content,
        String quote,long startMs,long endMs,String timeStatus,SearchResponse.Hit card) {
        @Override public String toString(){return "ComparisonToolSource[id="+claimId+"]";}
    }
    public record Item(long relationId,long revision,String kind,String explanation,String assessmentStatus,boolean reviewedByUser,
        String model,String algorithmVersion,Source a,Source b) {
        @Override public String toString(){return "ComparisonToolItem[id="+relationId+"]";}
    }
    public record Result(List<Item> items,int scanned,int staleExcluded,int hiddenExcluded,boolean hasMore) {
        public Result {items=List.copyOf(items);}
    }
    private final ClaimRelationService relations;
    private final ClaimComparisonReadMapper indexes;
    private final SearchService search;
    public SavedClaimComparisonReader(ClaimRelationService relations,ClaimComparisonReadMapper indexes,SearchService search){
        this.relations=relations;this.indexes=indexes;this.search=search;
    }
    public Result read(long owner,long video,Long reference,ClaimComparison.Kind kind){
        var page=relations.page(owner,video,reference,kind,0,10,false);
        var items=new ArrayList<Item>();int stale=0,hidden=0,valid=0;
        for(var view:page.items()){
            if(view.hidden() || view.a().hidden() || view.b().hidden()){hidden++;continue;}
            if(!view.basisStatus().equals("CURRENT")){stale++;continue;}
            valid++;if(items.size()>=2)continue;
            items.add(new Item(view.id(),view.revision(),view.kind(),view.explanation(),view.assessmentStatus(),view.reviewedByUser(),
                view.model(),view.algorithmVersion(),source(owner,view.a(),view.basisA()),source(owner,view.b(),view.basisB())));
        }
        return new Result(items,page.items().size(),stale,hidden,page.nextAfter()!=null || valid>items.size());
    }
    private Source source(long owner,ClaimService.View view,ClaimRelationStore.Basis basis){
        var c=basis.content();SearchResponse.Hit card=null;
        var ordinals=indexes.ordinals(owner,view.fragmentId(),c.sourceKind(),c.sourceOrdinal(),basis.startMs(),basis.endMs(),basis.quote(),
            LocalEmbeddingService.MODEL_ID,UnicodeChunker.VERSION,UnicodeChunker.LEGACY_VERSION,basis.sourceHash());
        // Existing search rehydrates only the current owner's supported active manifest, metadata and paths.
        var cards=search.evidenceCards(owner,view.fragmentId(),ordinals);
        for(var ordinal:ordinals){var candidate=cards.get(ordinal);if(candidate==null)continue;var match=candidate.match();
            if(candidate.fragmentId()==view.fragmentId() && match!=null && match.sourceKind().equals(c.sourceKind())
                && match.sourceOrdinal()!=null && match.sourceOrdinal().longValue()==c.sourceOrdinal()
                && Objects.equals(match.startMs(),basis.startMs())
                && (c.sourceKind().equals("OCR") ? match.endMs()==null || Objects.equals(match.endMs(),basis.endMs()) : Objects.equals(match.endMs(),basis.endMs()))
                && match.text()!=null && match.text().contains(basis.quote())){card=candidate;break;}
        }
        return new Source(view.id(),view.segmentId(),view.fragmentId(),view.title(),view.author(),c,basis.quote(),basis.startMs(),basis.endMs(),view.evidence().timeStatus(),card);
    }
}

package com.fragpicker.learning.plan;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.claim.ClaimComparisonReadMapper;
import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import com.fragpicker.knowledge.index.UnicodeChunker;
import com.fragpicker.knowledge.search.*;
import com.fragpicker.learning.topic.TopicService;
import com.fragpicker.user.UserAccountMapper;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Read-only adapter: no plan persistence, task submission, model or scheduling write dependency. */
@Service
@Profile("database")
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=30)
public class LearningPlanToolReader {
    public record TopicChoice(long id,String name,long fragmentCount,long segmentCount) {}
    public record Choices(List<TopicChoice> items,boolean hasMore) {public Choices{items=List.copyOf(items);}}
    public record Citation(String materialKey,String citation,String status) {}
    public record Preview(LearningPlan.Draft draft,List<Citation> citations,List<SearchResponse.Hit> cards) {
        public Preview{citations=List.copyOf(citations);cards=List.copyOf(cards);}
        @Override public String toString(){return "LearningPlanToolPreview[REDACTED]";}
    }
    private final LearningPlanPreviewService previews;private final TopicService topics;private final UserAccountMapper users;
    private final ClaimComparisonReadMapper indexes;private final SearchService search;
    public LearningPlanToolReader(LearningPlanPreviewService previews,TopicService topics,UserAccountMapper users,ClaimComparisonReadMapper indexes,SearchService search){
        this.previews=previews;this.topics=topics;this.users=users;this.indexes=indexes;this.search=search;
    }
    public Choices topics(long owner,String query){
        var user=owner>0?users.selectById(owner):null;
        if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw new ApiException(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");
        var page=topics.page(owner,query,null,null,5);
        return new Choices(page.items().stream().map(t->new TopicChoice(t.id(),t.name(),t.fragmentCount(),t.segmentCount())).toList(),page.nextBefore()!=null);
    }
    public Preview preview(long owner,LearningPlan.Request request){
        var draft=previews.preview(owner,request);var citations=new ArrayList<Citation>();var cards=new LinkedHashMap<String,SearchResponse.Hit>();
        var planned=new LinkedHashSet<String>();for(var day:draft.days())for(var step:day.steps())if(step.kind().equals("LEARN"))planned.add(step.materialKey());
        int examined=0;
        for(String key:planned){
            var material=draft.materials().stream().filter(m->m.key().equals(key)).findFirst().orElseThrow();
            if(examined++>=12){citations.add(new Citation(key,null,"NOT_INCLUDED_TOOL_CITATION_LIMIT"));continue;}
            SearchResponse.Hit card=null;
            // At most three evidence windows per material, twelve materials. No semantic search/model call.
            for(var source:material.evidence().stream().limit(3).toList()){
                var ordinals=indexes.ordinals(owner,material.fragmentId(),source.sourceKind(),source.sourceOrdinal(),source.startMs(),source.endMs(),source.text(),LocalEmbeddingService.MODEL_ID,UnicodeChunker.VERSION,UnicodeChunker.LEGACY_VERSION,source.sourceHash());
                var found=search.evidenceCards(owner,material.fragmentId(),ordinals);
                for(int ordinal:ordinals){var candidate=found.get(ordinal);if(candidate==null)continue;var match=candidate.match();
                    if(candidate.fragmentId()==material.fragmentId() && match!=null && match.chunkOrdinal()==ordinal && source.sourceKind().equals(match.sourceKind()) && match.sourceOrdinal()!=null && match.sourceOrdinal().longValue()==source.sourceOrdinal()
                        && Objects.equals(match.startMs(),source.startMs()) && (source.sourceKind().equals("OCR")?match.endMs()==null || Objects.equals(match.endMs(),source.endMs()):Objects.equals(match.endMs(),source.endMs()))
                        && match.text()!=null && match.text().contains(source.text())){card=candidate;break;}
                }
                if(card!=null)break;
            }
            String marker=card==null?null:"[资料"+card.fragmentId()+"#"+card.match().chunkOrdinal()+"]";
            if(card!=null)cards.putIfAbsent(marker,card);
            citations.add(new Citation(key,marker,card==null?"INDEX_EVIDENCE_UNAVAILABLE":"CURRENT_INDEX_MATCH"));
        }
        return new Preview(draft,citations,List.copyOf(cards.values()));
    }
}

package com.fragpicker.knowledge.search;

import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.knowledge.search.UnifiedSearchController.*;

/** Owned, read-only tool projection. The proof stays server-side, including across model latency. */
@Service
@Profile("database")
@Transactional(readOnly=true, isolation=Isolation.REPEATABLE_READ, timeout=65)
public class ToolKnowledgeSearch {
    private final UnifiedRerankService search;
    private final UnifiedEvidenceVerifier verifier;
    public ToolKnowledgeSearch(UnifiedRerankService search, SearchMapper data, ImageSearchMapper images) {
        this.search=search; this.verifier=new UnifiedEvidenceVerifier(data,images);
    }
    public record Entry(Item point, Evidence evidence) {}
    public record Reading(List<Entry> entries, Map<Channel,String> unavailable,
                          SearchResponse.Ranking ranking, String policy, Proof proof) {
        public Reading { entries=List.copyOf(entries); unavailable=Map.copyOf(unavailable); }
        @Override public String toString() { return "Reading[REDACTED]"; }
    }
    public static final class Proof {
        private final SearchScope scope;
        private final List<Item> points;
        private final Map<ImageSearchMapper.FrameKey,ImageSearchMapper.Proof> frames;
        private Proof(SearchScope scope,List<Item> points,Map<ImageSearchMapper.FrameKey,ImageSearchMapper.Proof> frames) {
            this.scope=scope; this.points=List.copyOf(points); this.frames=Map.copyOf(frames);
        }
        @Override public String toString() { return "ToolKnowledgeProof[REDACTED]"; }
    }
    public Reading read(long owner,SearchRequest request) {
        var scope=SearchService.validate(owner,request);
        var pool=new SearchScope(scope.userId(),scope.query(),scope.fromDate(),scope.toDate(),scope.category(),
                scope.author(),scope.keyword(),20,scope.intentKind(),scope.intentKeyword(),scope.platform(),scope.topicId());
        var result=search.search(owner,request,3);
        var entries=new ArrayList<Entry>(); var points=new ArrayList<Item>();
        record Identity(long video, SearchResponse.Match match, Long segment) {}
        var seen=new HashSet<Identity>();
        outer: for(var point:result.items()) for(var evidence:point.evidence()) {
            if(!seen.add(new Identity(point.fragmentId(),evidence.match(),evidence.segmentId())))continue;
            entries.add(new Entry(point,evidence));
            points.add(new Item(point.fragmentId(),point.title(),point.author(),point.businessDate(),point.videoMediaPath(),
                    point.coverMediaPath(),evidence.match(),List.of(evidence),point.score(),point.rerankScore()));
            if(entries.size()==5)break outer;
        }
        var frames=verifier.frames(pool,points); verifier.verify(pool,points,frames);
        return new Reading(entries,result.unavailable(),result.ranking(),result.policy(),new Proof(pool,points,frames));
    }
    public boolean current(long owner,Proof proof) {
        if(proof==null || owner!=proof.scope.userId())return false;
        try { verifier.verify(proof.scope,proof.points,proof.frames); return true; }
        catch(com.fragpicker.common.api.ApiException changed) { return false; }
    }
}

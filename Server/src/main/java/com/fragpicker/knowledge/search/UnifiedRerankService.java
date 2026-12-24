package com.fragpicker.knowledge.search;

import com.fragpicker.common.api.ApiException;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import static com.fragpicker.knowledge.search.UnifiedSearchController.*;

@Service
@Profile("database")
@org.springframework.transaction.annotation.Transactional(readOnly=true,
        isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ,timeout=65)
public class UnifiedRerankService {
    public static final String POLICY="TEXT_SLOTS_VISUAL_ANCHORED";
    private final SearchService search;
    private final ImageSearchService images;
    private final RerankClient client;
    private final SearchProperties limits;
    private final UnifiedEvidenceVerifier verifier;
    private final Semaphore active=new Semaphore(1);
    public UnifiedRerankService(SearchService search, ImageSearchService images, SearchMapper data,
                               ImageSearchMapper frames, ObjectProvider<RerankClient> client, SearchProperties limits) {
        this.search=search;this.images=images;this.client=client.getIfAvailable();this.limits=limits;
        this.verifier=new UnifiedEvidenceVerifier(data,frames);
    }
    public Result search(long owner, SearchRequest request, int perVideo) {
        var scope=SearchService.validate(owner,request);
        if(perVideo<1 || perVideo>10)throw SearchService.invalid();
        if(!active.tryAcquire())throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"SEARCH_BUSY","搜索正在处理，请稍后重试");
        try {
            long deadline=System.nanoTime()+limits.timeout().toNanos();
            var snapshot=UnifiedSearchController.collect(owner,request,search,images);
            var base=ordered(snapshot.points());
            if(client==null)return result(base,snapshot,scope,perVideo,"DISABLED",0,null);
            if(base.isEmpty())return result(base,snapshot,scope,perVideo,"EMPTY",0,null);
            var pool=new SearchScope(scope.userId(),scope.query(),scope.fromDate(),scope.toDate(),scope.category(),scope.author(),
                    scope.keyword(),20,scope.intentKind(),scope.intentKeyword(),scope.platform(),scope.topicId());
            var frames=verifier.frames(pool,base);
            var selected=new ArrayList<Item>();var docs=new ArrayList<String>();var slots=new ArrayList<Integer>();
            for(int i=0;i<base.size() && selected.size()<client.candidates();i++) {
                String document=verifier.document(base.get(i),frames);
                if(!document.isBlank()) { selected.add(base.get(i));docs.add(document);slots.add(i); }
            }
            if(selected.isEmpty())return result(base,snapshot,scope,perVideo,"NO_TEXT_EVIDENCE",0,null);
            verifier.verify(pool,selected,frames);
            double[] scores=null;String failure=null;
            try { scores=client.score(scope.query(),docs,deadline-java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(200)); }
            catch(RerankClient.Failure e) { failure=e.getMessage(); }
            verifier.verify(pool,selected,frames);
            if(failure!=null)return result(base,snapshot,scope,perVideo,"FALLBACK",selected.size(),failure);
            var indices=new ArrayList<Integer>();for(int i=0;i<selected.size();i++)indices.add(i);
            final double[] values=scores;
            indices.sort(Comparator.<Integer>comparingDouble(i->values[i]).reversed().thenComparingInt(i->i));
            var reranked=new ArrayList<>(base);
            for(int i=0;i<indices.size();i++) {
                int source=indices.get(i);var p=selected.get(source);
                reranked.set(slots.get(i),new Item(p.fragmentId(),p.title(),p.author(),p.businessDate(),p.videoMediaPath(),
                        p.coverMediaPath(),p.match(),p.evidence(),p.score(),values[source]));
            }
            return result(reranked,snapshot,scope,perVideo,"APPLIED",selected.size(),null);
        } catch(ApiException known) { throw known; }
        catch(Exception failure) { throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"SEARCH_UNAVAILABLE","搜索暂不可用，请稍后重试"); }
        finally { active.release(); }
    }
    private static Result result(List<Item> ordered, Snapshot snapshot, SearchScope scope,int perVideo,String state,int count,String reason) {
        return new Result(choose(ordered,scope.limit(),perVideo),snapshot.unavailable(),
                new SearchResponse.Ranking(state,"APPLIED".equals(state)?RerankClient.MODEL:null,count,reason),
                "APPLIED".equals(state)?POLICY:"RRF");
    }
}

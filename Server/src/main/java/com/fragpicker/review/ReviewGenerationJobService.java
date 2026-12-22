package com.fragpicker.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.user.UserAccountMapper;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Public projections never serialize durable input JSON, raw model output, ownership or lease tokens. */
@Service
@Profile("database")
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class ReviewGenerationJobService {
    public record Capability(boolean enabled,String draftVersion,boolean confirmationRequired,boolean reviewRequired){}
    public record Job(long id,long segmentId,long fragmentId,String inputFingerprint,String pricingFingerprint,String version,
        String state,String callState,long revision,LocalDateTime dueAt,String errorCode,Long usageId,String model,
        boolean chargesMayHaveOccurred,LocalDateTime createdAt,LocalDateTime updatedAt){}
    public record Detail(Job job,String evidenceStatus,ReviewDrafts.Batch drafts){}
    public record Page(List<Job> items,Long nextAfter){}
    private final ReviewGenerationQueue queue;private final ReviewGenerationMapper jobs;private final UserAccountMapper users;
    private final ReviewDraftPreviewService previews;private final ReviewGenerationSettings settings;private final ObjectMapper json;
    public ReviewGenerationJobService(ReviewGenerationQueue queue,ReviewGenerationMapper jobs,UserAccountMapper users,ReviewDraftPreviewService previews,ReviewGenerationSettings settings,ObjectMapper json){
        this.queue=queue;this.jobs=jobs;this.users=users;this.previews=previews;this.settings=settings;this.json=json;
    }
    public Capability capabilities(){return new Capability(settings.enabled(),ReviewDrafts.VERSION,true,true);}
    private Job view(ReviewGenerationMapper.Row r){return new Job(r.id(),r.segmentId(),r.fragmentId(),r.inputHash(),r.pricingHash(),r.algorithmVersion(),r.state(),r.callState(),r.revision(),r.dueAt(),r.errorCode(),r.usageId(),r.model(),r.usageId()!=null || !r.callState().equals("NOT_STARTED"),r.createdAt(),r.updatedAt());}
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Job submit(long owner,String key,ReviewGenerationQueue.Confirmation input){
        var user=users.lockById(owner);if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");
        if(key==null || !key.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))throw fail(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY");
        var previous=jobs.prior(owner,UUID.fromString(key).toString());
        // An exact replay can retrieve its original receipt even after the operator disables generation.
        if(previous==null){
            if(!settings.enabled())throw fail(HttpStatus.CONFLICT,"REVIEW_GENERATION_DISABLED");
            if(input==null || input.segmentId()<1 || !input.confirmed())throw fail(HttpStatus.BAD_REQUEST,"REVIEW_CONFIRMATION_REQUIRED");
            if(!previews.preview(owner,input.segmentId()).budget().currentQuote().providerEnabled())throw fail(HttpStatus.CONFLICT,"REVIEW_PROVIDER_DISABLED");
        }
        return view(queue.enqueue(owner,key,input));
    }
    public Page page(long owner,long after,int limit){
        if(after<0 || limit<1 || limit>50)throw fail(HttpStatus.BAD_REQUEST,"INVALID_REVIEW_JOB_PAGE");
        var rows=jobs.page(owner,after,limit+1);boolean more=rows.size()>limit;var selected=rows.subList(0,Math.min(limit,rows.size()));
        return new Page(selected.stream().map(this::view).toList(),more?selected.getLast().id():null);
    }
    public Detail get(long owner,long id){
        var row=queue.get(owner,id);if(!row.state().equals("SUCCEEDED"))return new Detail(view(row),"NOT_CHECKED",null);
        ReviewDraftPreviewService.Preview current;
        try{current=previews.preview(owner,row.segmentId());}catch(ApiException e){
            if(e.status()!=HttpStatus.NOT_FOUND && e.status()!=HttpStatus.CONFLICT)throw e;
            return new Detail(view(row),"STALE",null);
        }
        if(!current.inputFingerprint().equals(row.inputHash()) || !ReviewDrafts.VERSION.equals(row.algorithmVersion()))return new Detail(view(row),"STALE",null);
        try{return new Detail(view(row),"CURRENT",new ReviewDrafts(json).parse(row.responseText(),current.sources().stream().map(ReviewDraftSourceMapper.Source::sample).toList()));}
        catch(IllegalArgumentException e){return new Detail(view(row),"INVALID_RESPONSE",null);}
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Job cancel(long owner,long id,Long revision){
        if(revision==null || revision<1)throw fail(HttpStatus.BAD_REQUEST,"INVALID_REVIEW_JOB_REVISION");
        queue.cancel(owner,id,revision);return view(queue.get(owner,id));
    }
    private static ApiException fail(HttpStatus status,String code){return new ApiException(status,code,"请核对出题能力、来源预览、报价及任务状态");}
}

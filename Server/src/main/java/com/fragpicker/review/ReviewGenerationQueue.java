package com.fragpicker.review;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.user.UserAccountMapper;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Durable owner-scoped queue. Model calls occur outside queue transactions. */
@Service
@Profile("database")
@Transactional(isolation=Isolation.READ_COMMITTED,timeout=10)
public class ReviewGenerationQueue {
    public record Confirmation(long segmentId,String inputFingerprint,String pricingFingerprint,boolean confirmed){}
    public record Lease(long owner,long id,String token,boolean responseSaved){}
    private final ReviewGenerationMapper jobs;
    private final ReviewDraftPreviewService previews;
    private final UserAccountMapper users;
    private final ObjectMapper json;
    public ReviewGenerationQueue(ReviewGenerationMapper jobs,ReviewDraftPreviewService previews,UserAccountMapper users,ObjectMapper json){this.jobs=jobs;this.previews=previews;this.users=users;this.json=json;}
    private void owner(long id){var u=id>0?users.lockById(id):null;if(u==null || !Boolean.TRUE.equals(u.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");}
    private static String fingerprint(String value){if(value==null || !value.matches("[a-f0-9]{64}"))throw fail(HttpStatus.BAD_REQUEST,"INVALID_REVIEW_CONFIRMATION");return value;}
    public ReviewGenerationMapper.Row enqueue(long owner,String rawKey,Confirmation input){
        if(input==null || input.segmentId()<1 || !input.confirmed())throw fail(HttpStatus.BAD_REQUEST,"REVIEW_CONFIRMATION_REQUIRED");
        if(rawKey==null || !rawKey.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))throw fail(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY");
        String key=UUID.fromString(rawKey).toString(),hash=fingerprint(input.inputFingerprint()),price=fingerprint(input.pricingFingerprint());owner(owner);
        var prior=jobs.prior(owner,key);
        if(prior!=null){if(prior.segmentId()!=input.segmentId() || !prior.inputHash().equals(hash) || !prior.pricingHash().equals(price))throw fail(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT");return prior;}
        var current=previews.preview(owner,input.segmentId());
        if(!current.inputFingerprint().equals(hash))throw fail(HttpStatus.CONFLICT,"REVIEW_PREVIEW_CHANGED");
        if(!current.budget().currentQuote().fingerprint().equals(price))throw fail(HttpStatus.CONFLICT,"MODEL_PRICING_CHANGED");
        if(jobs.active(owner)>=3)throw fail(HttpStatus.TOO_MANY_REQUESTS,"REVIEW_QUEUE_FULL");
        var snapshot=new ReviewDraftPreviewService.Snapshot(owner,current.segmentId(),current.fragmentId(),current.segmentRevision(),current.startMs(),current.endMs(),current.draftVersion(),current.evidenceScope(),current.sources());
        try{jobs.insert(owner,key,current,price,json.writeValueAsString(snapshot));}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Review snapshot encoding failed");}
        return jobs.prior(owner,key);
    }
    @Transactional(readOnly=true)
    public ReviewGenerationMapper.Row get(long owner,long id){var row=id>0?jobs.get(owner,id):null;if(row==null)throw fail(HttpStatus.NOT_FOUND,"REVIEW_JOB_UNAVAILABLE");return row;}
    public void cancel(long owner,long id,long revision){
        owner(owner);var row=jobs.lock(owner,id);if(row==null)throw fail(HttpStatus.NOT_FOUND,"REVIEW_JOB_UNAVAILABLE");
        if(row.state().equals("CANCELLED"))return;
        if(row.revision()!=revision || row.state().equals("SUCCEEDED"))throw fail(HttpStatus.CONFLICT,"REVIEW_JOB_CHANGED");
        jobs.stop(owner,id,"CANCELLED",null);
    }
    public Optional<Lease> claim(){
        var ref=jobs.next();if(ref==null)return Optional.empty();var user=users.lockById(ref.userId());if(user==null)return Optional.empty();
        var row=jobs.lock(ref.userId(),ref.id());if(row==null)return Optional.empty();
        if(!Boolean.TRUE.equals(user.getEnabled())){jobs.stop(row.userId(),row.id(),"CANCELLED","ACCOUNT_DISABLED");return Optional.empty();}
        var now=LocalDateTime.now(ZoneOffset.UTC);
        boolean due=Set.of("PENDING","BUDGET_WAIT").contains(row.state()) && row.leaseToken()==null && !row.dueAt().isAfter(now);
        boolean expired=row.state().equals("RUNNING") && row.leaseExpiresAt()!=null && !row.leaseExpiresAt().isAfter(now);
        if(!due && !expired)return Optional.empty();
        if(row.callState().equals("STARTED")){jobs.stop(row.userId(),row.id(),"UNKNOWN","CALL_OUTCOME_UNKNOWN");return Optional.empty();}
        // A queued lease is never permission to call a model. Future admission must atomically commit usage + STARTED fence.
        ReviewDraftPreviewService.Preview current;
        try{current=previews.preview(row.userId(),row.segmentId());}catch(ApiException e){
            if(e.status()==HttpStatus.NOT_FOUND || e.status()==HttpStatus.CONFLICT){jobs.stop(row.userId(),row.id(),"FAILED","REVIEW_INPUT_CHANGED");return Optional.empty();}throw e;
        }
        if(!current.inputFingerprint().equals(row.inputHash()) || !row.algorithmVersion().equals(ReviewDrafts.VERSION)){
            jobs.stop(row.userId(),row.id(),"FAILED","REVIEW_INPUT_CHANGED");return Optional.empty();
        }
        if(row.callState().equals("NOT_STARTED") && !current.budget().currentQuote().fingerprint().equals(row.pricingHash())){jobs.stop(row.userId(),row.id(),"FAILED","MODEL_PRICING_CHANGED");return Optional.empty();}
        String token=UUID.randomUUID().toString();jobs.claim(row.userId(),row.id(),token);return Optional.of(new Lease(row.userId(),row.id(),token,row.callState().equals("RESPONSE_SAVED")));
    }
    /** Revalidate current evidence after the network call; cancellation or a replaced lease wins. */
    public boolean complete(Lease lease){
        var row=leased(lease);if(row==null)return false;
        if(!row.callState().equals("RESPONSE_SAVED"))throw new IllegalStateException("Review checkpoint required");
        try{
            var current=previews.preview(lease.owner(),row.segmentId());
            if(!current.inputFingerprint().equals(row.inputHash())){jobs.stop(lease.owner(),lease.id(),"FAILED","REVIEW_INPUT_CHANGED");return false;}
            new ReviewDrafts(json).parse(row.responseText(),current.sources().stream().map(ReviewDraftSourceMapper.Source::sample).toList());
        }catch(ApiException e){
            if(e.status()!=HttpStatus.NOT_FOUND && e.status()!=HttpStatus.CONFLICT)throw e;
            jobs.stop(lease.owner(),lease.id(),"FAILED","REVIEW_INPUT_CHANGED");return false;
        }
        jobs.stop(lease.owner(),lease.id(),"SUCCEEDED",null);return true;
    }
    public void failed(Lease lease,String admissionCode,LocalDateTime retryAt){
        var row=leased(lease);if(row==null)return;
        if(row.callState().equals("STARTED")){jobs.stop(lease.owner(),lease.id(),"UNKNOWN","CALL_OUTCOME_UNKNOWN");return;}
        if(row.callState().equals("RESPONSE_SAVED")){jobs.stop(lease.owner(),lease.id(),"FAILED","REVIEW_RESPONSE_OR_PERSISTENCE_FAILED");return;}
        if(admissionCode!=null && Set.of("AI_BUDGET_CALL_LIMIT","AI_BUDGET_COST_LIMIT","AI_BUDGET_OVERRUN_REVIEW","AI_BUDGET_UNPRICED_USAGE","AI_BUDGET_CURRENCY_CHANGED").contains(admissionCode)){
            jobs.defer(lease.owner(),lease.id(),retryAt,admissionCode);return;
        }
        jobs.stop(lease.owner(),lease.id(),"FAILED",admissionCode==null?"REVIEW_GENERATION_FAILED":admissionCode);
    }
    private ReviewGenerationMapper.Row leased(Lease lease){
        var user=users.lockById(lease.owner());var row=jobs.lock(lease.owner(),lease.id());
        if(row==null || !row.state().equals("RUNNING") || !Objects.equals(row.leaseToken(),lease.token()))return null;
        if(user==null || !Boolean.TRUE.equals(user.getEnabled())){jobs.stop(lease.owner(),lease.id(),"CANCELLED","ACCOUNT_DISABLED");return null;}
        if(row.leaseExpiresAt()==null || !row.leaseExpiresAt().isAfter(LocalDateTime.now(ZoneOffset.UTC)))return null;
        return row;
    }
    private static ApiException fail(HttpStatus status,String code){return new ApiException(status,code,"请重新预览本人来源、报价与任务状态后确认");}
}

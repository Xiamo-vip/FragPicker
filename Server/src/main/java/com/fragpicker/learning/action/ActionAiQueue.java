package com.fragpicker.learning.action;

import com.fragpicker.review.ReviewDraftSourceMapper;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.usage.UsageLedgerService;
import com.fragpicker.user.UserAccountMapper;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Internal durable queue. A lease alone never authorizes model I/O or creates a paid-call fence. */
@Service
@Profile("database")
@Transactional(isolation=Isolation.READ_COMMITTED,timeout=10)
public class ActionAiQueue {
    public record Confirmation(long segmentId,String goal,String inputFingerprint,String pricingFingerprint,boolean confirmed){
        @Override public String toString(){return "Action AIConfirmation[REDACTED]";}
    }
    public record Lease(long owner,long id,String token,boolean responseSaved){
        @Override public String toString(){return "Action AILease[id="+id+"]";}
    }
    private static final Set<String> BUDGET_REASONS=Set.of("AI_BUDGET_CALL_LIMIT","AI_BUDGET_COST_LIMIT","AI_BUDGET_OVERRUN_REVIEW","AI_BUDGET_UNPRICED_USAGE","AI_BUDGET_CURRENCY_CHANGED");
    private final ActionAiMapper jobs;private final ActionAiPreviewService previews;private final UserAccountMapper users;
    private final UsageLedgerService usage;private final ObjectMapper json;
    public ActionAiQueue(ActionAiMapper jobs,ActionAiPreviewService previews,UserAccountMapper users,UsageLedgerService usage,ObjectMapper json){
        this.jobs=jobs;this.previews=previews;this.users=users;this.usage=usage;
        this.json=json.copy().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);
    }
    private void owner(long id){var u=id>0?users.lockById(id):null;if(u==null || !Boolean.TRUE.equals(u.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");}
    private static String hash(String value){if(value==null || !value.matches("[a-f0-9]{64}"))throw fail(HttpStatus.BAD_REQUEST,"INVALID_ACTION_AI_CONFIRMATION");return value;}
    public ActionAiMapper.Row enqueue(long owner,String rawKey,Confirmation input){
        if(input==null || input.segmentId()<1 || !input.confirmed())throw fail(HttpStatus.BAD_REQUEST,"ACTION_AI_CONFIRMATION_REQUIRED");
        String text;try{text=ActionModelDrafts.goal(input.goal());}catch(IllegalArgumentException e){throw fail(HttpStatus.BAD_REQUEST,"INVALID_ACTION_AI_GOAL");}
        if(rawKey==null || !rawKey.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))throw fail(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY");
        String key=UUID.fromString(rawKey).toString(),fingerprint=hash(input.inputFingerprint()),price=hash(input.pricingFingerprint());owner(owner);
        var previous=jobs.prior(owner,key);
        if(previous!=null){
            // Same UUID cannot substitute a new explanation even if a client reuses the old fingerprint.
            var saved=snapshot(previous);
            if(previous.segmentId()!=input.segmentId() || !previous.inputHash().equals(fingerprint) || !previous.pricingHash().equals(price) || !saved.goal().equals(text))throw fail(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT");
            return previous;
        }
        var current=previews.preview(owner,input.segmentId(),text);
        if(!current.inputFingerprint().equals(fingerprint))throw fail(HttpStatus.CONFLICT,"ACTION_AI_PREVIEW_CHANGED");
        if(!usage.budget(owner).currentQuote().fingerprint().equals(price))throw fail(HttpStatus.CONFLICT,"MODEL_PRICING_CHANGED");
        if(jobs.active(owner)>=3)throw fail(HttpStatus.TOO_MANY_REQUESTS,"ACTION_AI_QUEUE_FULL");
        var snapshot=new ActionAiPreviewService.Snapshot(owner,current.segmentId(),current.fragmentId(),current.segmentRevision(),current.startMs(),current.endMs(),current.version(),current.evidenceScope(),text,current.sourceFingerprint(),current.sources());
        try{jobs.insert(owner,key,current,price,json.writeValueAsString(snapshot));}catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException("Action AI snapshot encoding failed");}
        return jobs.prior(owner,key);
    }
    @Transactional(readOnly=true)
    public ActionAiMapper.Row get(long owner,long id){var row=id>0?jobs.get(owner,id):null;if(row==null)throw fail(HttpStatus.NOT_FOUND,"ACTION_AI_JOB_UNAVAILABLE");return row;}
    public void cancel(long owner,long id,long revision){
        if(revision<1)throw fail(HttpStatus.BAD_REQUEST,"INVALID_ACTION_AI_JOB_REVISION");
        owner(owner);var row=jobs.lock(owner,id);if(row==null)throw fail(HttpStatus.NOT_FOUND,"ACTION_AI_JOB_UNAVAILABLE");
        if(row.state().equals("CANCELLED"))return;
        if(row.revision()!=revision || row.state().equals("SUCCEEDED"))throw fail(HttpStatus.CONFLICT,"ACTION_AI_JOB_CHANGED");
        jobs.stop(owner,id,"CANCELLED",null);
    }
    public Optional<Lease> claim(){
        var ref=jobs.next();if(ref==null)return Optional.empty();var user=users.lockById(ref.userId());if(user==null)return Optional.empty();
        var row=jobs.lock(ref.userId(),ref.id());if(row==null)return Optional.empty();
        if(!Boolean.TRUE.equals(user.getEnabled())){jobs.stop(row.userId(),row.id(),"CANCELLED","ACCOUNT_DISABLED");return Optional.empty();}
        var now=jobs.now();
        boolean due=Set.of("PENDING","BUDGET_WAIT").contains(row.state()) && row.leaseToken()==null && !row.dueAt().isAfter(now);
        boolean expired=row.state().equals("RUNNING") && row.leaseExpiresAt()!=null && !row.leaseExpiresAt().isAfter(now);
        if(!due && !expired)return Optional.empty();
        if(row.callState().equals("STARTED")){jobs.stop(row.userId(),row.id(),"UNKNOWN","CALL_OUTCOME_UNKNOWN");return Optional.empty();}
        ActionAiPreviewService.Snapshot frozen;
        try{frozen=snapshot(row);}catch(ApiException e){jobs.stop(row.userId(),row.id(),"FAILED","ACTION_AI_SNAPSHOT_INVALID");return Optional.empty();}
        if(!current(row,frozen)){jobs.stop(row.userId(),row.id(),"FAILED","ACTION_AI_INPUT_CHANGED");return Optional.empty();}
        if(row.callState().equals("NOT_STARTED") && !usage.budget(row.userId()).currentQuote().fingerprint().equals(row.pricingHash())){
            jobs.stop(row.userId(),row.id(),"FAILED","MODEL_PRICING_CHANGED");return Optional.empty();
        }
        String token=UUID.randomUUID().toString();jobs.claim(row.userId(),row.id(),token);return Optional.of(new Lease(row.userId(),row.id(),token,row.callState().equals("RESPONSE_SAVED")));
    }
    /** A stored response may be validated on resume, never regenerated just to repair local persistence. */
    public boolean complete(Lease lease){
        var row=leased(lease);if(row==null)return false;
        if(!row.callState().equals("RESPONSE_SAVED"))throw new IllegalStateException("Action AI response checkpoint required");
        ActionAiPreviewService.Snapshot frozen;
        try{frozen=snapshot(row);}catch(ApiException e){jobs.stop(row.userId(),row.id(),"FAILED","ACTION_AI_SNAPSHOT_INVALID");return false;}
        if(!current(row,frozen)){jobs.stop(row.userId(),row.id(),"FAILED","ACTION_AI_INPUT_CHANGED");return false;}
        try{new ActionModelDrafts(json).parse(row.responseText(),frozen.goal(),frozen.sources().stream().map(ReviewDraftSourceMapper.Source::sample).toList());}
        catch(IllegalArgumentException e){jobs.stop(row.userId(),row.id(),"FAILED","ACTION_AI_RESPONSE_INVALID");return false;}
        jobs.stop(lease.owner(),lease.id(),"SUCCEEDED",null);return true;
    }
    public void failed(Lease lease,String admissionCode,LocalDateTime retryAt){
        var row=leased(lease);if(row==null)return;
        if(row.callState().equals("STARTED")){jobs.stop(lease.owner(),lease.id(),"UNKNOWN","CALL_OUTCOME_UNKNOWN");return;}
        if(row.callState().equals("RESPONSE_SAVED")){jobs.stop(lease.owner(),lease.id(),"FAILED","ACTION_AI_RESPONSE_OR_PERSISTENCE_FAILED");return;}
        if(BUDGET_REASONS.contains(admissionCode==null?"":admissionCode)){
            if(retryAt==null || !retryAt.isAfter(jobs.now()))throw new IllegalArgumentException("Action AI budget retry must be in the future");
            jobs.defer(lease.owner(),lease.id(),retryAt,admissionCode);return;
        }
        String reason=switch(admissionCode==null?"":admissionCode){
            case "AI_ACTION_SOURCE_CHANGED"->"ACTION_AI_INPUT_CHANGED";
            case "AI_BUDGET_PRICING_CHANGED"->"MODEL_PRICING_CHANGED";
            case "AI_ACTION_PROVIDER_DISABLED"->"ACTION_AI_PROVIDER_DISABLED";
            case "AI_BUDGET_INPUT_BOUND"->"ACTION_AI_INPUT_BOUND";
            default->"ACTION_AI_GENERATION_FAILED";
        };
        jobs.stop(lease.owner(),lease.id(),"FAILED",reason);
    }
    private ActionAiMapper.Row leased(Lease lease){
        if(lease==null || lease.token()==null)return null;
        var user=users.lockById(lease.owner());var row=jobs.lock(lease.owner(),lease.id());
        if(row==null || !row.state().equals("RUNNING") || !Objects.equals(row.leaseToken(),lease.token()))return null;
        if(user==null || !Boolean.TRUE.equals(user.getEnabled())){jobs.stop(lease.owner(),lease.id(),"CANCELLED","ACCOUNT_DISABLED");return null;}
        if(row.leaseExpiresAt()==null || !row.leaseExpiresAt().isAfter(jobs.now()))return null;
        return row;
    }
    private boolean current(ActionAiMapper.Row row,ActionAiPreviewService.Snapshot frozen){
        try{return previews.preview(row.userId(),row.segmentId(),frozen.goal()).inputFingerprint().equals(row.inputHash());}
        catch(ApiException e){if(e.status()!=HttpStatus.NOT_FOUND && e.status()!=HttpStatus.CONFLICT)throw e;return false;}
    }
    /** Internal admission/gateway helper; joins the caller transaction, never admits or performs I/O. */
    @Transactional(readOnly=true,isolation=Isolation.READ_COMMITTED,noRollbackFor=ApiException.class)
    public ActionAiPreviewService.Snapshot confirmedInput(ActionAiMapper.Row row){
        var frozen=snapshot(row);if(!current(row,frozen))throw fail(HttpStatus.CONFLICT,"ACTION_AI_INPUT_CHANGED");return frozen;
    }
    @Transactional(readOnly=true,noRollbackFor=ApiException.class)
    public ActionAiPreviewService.Snapshot frozenInput(long owner,long id){return snapshot(get(owner,id));}
    private ActionAiPreviewService.Snapshot snapshot(ActionAiMapper.Row row){
        try{
            var frozen=json.readValue(row.inputJson(),ActionAiPreviewService.Snapshot.class);
            if(frozen.owner()!=row.userId() || frozen.segmentId()!=row.segmentId() || frozen.fragmentId()!=row.fragmentId()
                || !ActionModelDrafts.VERSION.equals(row.algorithmVersion()) || !row.algorithmVersion().equals(frozen.version())
                || !ActionAiPreviewService.SCOPE.equals(frozen.selectionVersion()) || !previews.fingerprint(frozen).equals(row.inputHash()))throw new IllegalArgumentException();
            ActionModelDrafts.goal(frozen.goal());new ActionModelDrafts(json).request(frozen.goal(),frozen.sources().stream().map(ReviewDraftSourceMapper.Source::sample).toList());return frozen;
        }catch(RuntimeException | com.fasterxml.jackson.core.JsonProcessingException e){throw fail(HttpStatus.CONFLICT,"ACTION_AI_SNAPSHOT_INVALID");}
    }
    private static ApiException fail(HttpStatus status,String code){return new ApiException(status,code,"请核对练习方向、来源预览、报价与任务状态");}
}

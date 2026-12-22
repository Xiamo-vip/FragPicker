package com.fragpicker.knowledge.claim.compare;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.claim.ClaimStore;
import com.fragpicker.usage.*;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
@Transactional(isolation=Isolation.READ_COMMITTED,timeout=10)
public class ComparisonJobService {
    public record Create(List<Long> fragmentIds,String inputFingerprint,String pricingFingerprint,boolean confirmed){}
    public record Change(Long expectedRevision,boolean confirmed,String pricingFingerprint){}
    public record Preview(CompareInput input,List<Long> unavailableVideoIds,String inputFingerprint,UsageLedgerService.BudgetView budget,
        boolean enabled,boolean canSubmit,int maxModelCalls,boolean notExhaustive){}
    public record View(long id,List<Long> fragmentIds,String state,String callState,long revision,String errorCode,Long usageId,String model,String algorithmVersion,
        boolean chargesMayHaveOccurred,boolean enabled,LocalDateTime dueAt,LocalDateTime leaseExpiresAt,LocalDateTime createdAt,LocalDateTime updatedAt){}
    public record Detail(View task,CompareInput input,String inputStatus,ComparisonJobStore.Report report){}
    public record Page(List<View> items,Long nextAfter){}
    private final ComparisonJobMapper jobs;private final ComparisonJobStore store;private final ClaimStore owners;private final UsageLedgerService usage;private final ComparisonProperties properties;
    public ComparisonJobService(ComparisonJobMapper jobs,ComparisonJobStore store,ClaimStore owners,UsageLedgerService usage,ComparisonProperties properties){this.jobs=jobs;this.store=store;this.owners=owners;this.usage=usage;this.properties=properties;}
    private static ApiException fail(HttpStatus status,String code){return new ApiException(status,code,"请重新预览本人视频观点、输入版本与模型预算后确认");}
    private static List<Long> videos(List<Long> values){
        if(values==null || values.size()<2 || values.size()>4 || values.stream().anyMatch(v->v==null || v<1) || values.stream().distinct().count()!=values.size())throw fail(HttpStatus.BAD_REQUEST,"INVALID_COMPARISON_SELECTION");
        return values.stream().sorted().toList();
    }
    private static String fingerprint(String value){if(value==null || !value.matches("[a-f0-9]{64}"))throw fail(HttpStatus.BAD_REQUEST,"INVALID_COMPARISON_CONFIRMATION");return value;}
    private static String key(String value){if(value==null || !value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))throw fail(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY");return UUID.fromString(value).toString();}
    private void owner(long owner){if(!owners.lockOwner(owner))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");}
    private ComparisonJobMapper.Row row(long owner,long id){var row=id>0?jobs.get(owner,id):null;if(row==null)throw fail(HttpStatus.NOT_FOUND,"COMPARISON_JOB_NOT_FOUND");return row;}
    private View view(ComparisonJobMapper.Row row){var list=new ArrayList<Long>();list.add(row.videoA());list.add(row.videoB());if(row.videoC()!=null)list.add(row.videoC());if(row.videoD()!=null)list.add(row.videoD());
        return new View(row.id(),List.copyOf(list),row.state(),row.callState(),row.revision(),row.errorCode(),row.usageId(),row.model(),row.algorithmVersion(),!row.callState().equals("NOT_STARTED"),properties.enabled(),row.dueAt(),row.leaseExpiresAt(),row.createdAt(),row.updatedAt());}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Preview preview(long owner,List<Long> selection){
        var input=store.snapshot(owner,videos(selection));var budget=usage.budget(owner);
        var unavailable=input.videoIds().stream().filter(v->input.claims().stream().noneMatch(c->c.videoId()==v)).toList();
        return new Preview(input,unavailable,store.hashInput(input),budget,properties.enabled(),properties.enabled() && budget.currentQuote().providerEnabled() && input.ready(),1,true);
    }
    public View create(long owner,String rawKey,Create input){
        if(input==null || !input.confirmed())throw fail(HttpStatus.BAD_REQUEST,"COMPARISON_CONFIRMATION_REQUIRED");var videos=videos(input.fragmentIds());String key=key(rawKey);
        String hash=fingerprint(input.inputFingerprint()),price=fingerprint(input.pricingFingerprint());String request=store.hash(List.of(videos,hash,price));owner(owner);
        var prior=jobs.prior(owner,key);if(prior!=null){if(!prior.requestFingerprint().equals(request))throw fail(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT");return view(prior);}
        var current=store.snapshot(owner,videos);var budget=usage.budget(owner);
        if(!properties.enabled() || !budget.currentQuote().providerEnabled())throw fail(HttpStatus.SERVICE_UNAVAILABLE,"MANUAL_COMPARISON_DISABLED");
        if(!current.ready())throw fail(HttpStatus.CONFLICT,"COMPARISON_EVIDENCE_MISSING");
        if(!store.hashInput(current).equals(hash))throw fail(HttpStatus.CONFLICT,"COMPARISON_PREVIEW_CHANGED");
        if(!budget.currentQuote().fingerprint().equals(price))throw fail(HttpStatus.CONFLICT,"MODEL_PRICING_CHANGED");
        if(jobs.active(owner)>=3)throw fail(HttpStatus.TOO_MANY_REQUESTS,"COMPARISON_QUEUE_FULL");
        jobs.insert(new ComparisonJobMapper.NewJob(owner,videos.get(0),videos.get(1),videos.size()>2?videos.get(2):null,videos.size()>3?videos.get(3):null,key,request,hash,price,store.encode(current),ClaimPairComparer.VERSION));return view(row(owner,jobs.inserted()));
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Detail get(long owner,long id){var row=row(owner,id);var input=store.input(row.inputJson());return new Detail(view(row),input,store.current(owner,input).size()==input.claims().size()?"CURRENT":"STALE",store.report(row.reportJson()));}
    @Transactional(readOnly=true)
    public Page list(long owner,long after,int limit){if(after<0 || limit<1 || limit>50)throw fail(HttpStatus.BAD_REQUEST,"INVALID_COMPARISON_PAGE");var rows=jobs.list(owner,after,limit+1);var items=rows.stream().limit(limit).map(this::view).toList();return new Page(items,rows.size()>limit?items.getLast().id():null);}
    public View change(long owner,long id,String action,Change input){
        if(input==null || input.expectedRevision()==null || input.expectedRevision()<1)throw fail(HttpStatus.BAD_REQUEST,"INVALID_COMPARISON_CHANGE");owner(owner);var row=jobs.lock(owner,id);if(row==null)throw fail(HttpStatus.NOT_FOUND,"COMPARISON_JOB_NOT_FOUND");
        if(action.equals("cancel") && row.state().equals("CANCELLED"))return view(row);
        if(row.revision()!=input.expectedRevision())throw fail(HttpStatus.CONFLICT,"COMPARISON_JOB_CHANGED");
        if(action.equals("cancel")){
            if(row.state().equals("SUCCEEDED"))throw fail(HttpStatus.CONFLICT,"COMPARISON_JOB_FINISHED");
            jobs.stop(owner,id,"CANCELLED",null,LocalDateTime.now(ZoneOffset.UTC));
        }else if(action.equals("resume")){
            boolean local=row.callState().equals("RESPONSE_SAVED") && row.state().equals("FAILED") && "COMPARISON_PERSISTENCE_FAILED".equals(row.errorCode());
            boolean notStarted=row.callState().equals("NOT_STARTED") && Set.of("FAILED","BUDGET_WAIT").contains(row.state());
            if(!properties.enabled() || !input.confirmed() || !local && !notStarted)throw fail(HttpStatus.CONFLICT,"COMPARISON_NOT_RESUMABLE");
            var snapshot=store.input(row.inputJson());if(store.current(owner,snapshot).size()!=snapshot.claims().size())throw fail(HttpStatus.CONFLICT,"COMPARISON_INPUT_CHANGED");
            String pricing=row.pricingHash();if(notStarted){var quote=usage.budget(owner).currentQuote();if(!quote.providerEnabled() || !quote.fingerprint().equals(fingerprint(input.pricingFingerprint())))throw fail(HttpStatus.CONFLICT,"MODEL_PRICING_CHANGED");pricing=quote.fingerprint();}
            jobs.resume(owner,id,pricing);
        }else throw fail(HttpStatus.BAD_REQUEST,"INVALID_COMPARISON_ACTION");return view(row(owner,id));
    }
}

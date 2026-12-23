package com.fragpicker.learning.action;

import com.fragpicker.review.ReviewDraftSourceMapper;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.usage.UsageLedgerService;
import com.fragpicker.user.UserAccountMapper;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Owned public projections: never expose snapshots, raw provider replies, owner IDs or lease tokens. */
@Service
@Profile("database")
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
public class ActionAiJobService {
    public record Capability(boolean enabled,String version,boolean confirmationRequired,boolean reviewRequired,String evidenceScope){}
    public record Job(long id,long segmentId,long fragmentId,String inputFingerprint,String pricingFingerprint,String version,
                      String state,String callState,long revision,LocalDateTime dueAt,String errorCode,Long usageId,String model,
                      boolean chargesMayHaveOccurred,LocalDateTime createdAt,LocalDateTime updatedAt){}
    public record Detail(Job job,String evidenceStatus,String goal,ActionModelDrafts.Result drafts){
        @Override public String toString(){return "Action AIJobDetail[id="+job.id()+"]";}
    }
    public record Page(List<Job> items,Long nextAfter){public Page{items=List.copyOf(items);}}
    private final ActionAiQueue queue;private final ActionAiMapper jobs;private final UserAccountMapper users;
    private final ActionAiSettings settings;private final UsageLedgerService usage;private final ObjectMapper json;
    public ActionAiJobService(ActionAiQueue queue,ActionAiMapper jobs,UserAccountMapper users,ActionAiSettings settings,UsageLedgerService usage,ObjectMapper json){this.queue=queue;this.jobs=jobs;this.users=users;this.settings=settings;this.usage=usage;this.json=json;}
    public Capability capabilities(){return new Capability(settings.enabled(),ActionModelDrafts.VERSION,true,true,ActionAiPreviewService.SCOPE);}
    private void owner(long id){var user=id>0?users.selectById(id):null;if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");}
    private Job view(ActionAiMapper.Row r){return new Job(r.id(),r.segmentId(),r.fragmentId(),r.inputHash(),r.pricingHash(),r.algorithmVersion(),r.state(),r.callState(),r.revision(),r.dueAt(),r.errorCode(),r.usageId(),r.model(),r.usageId()!=null || !r.callState().equals("NOT_STARTED"),r.createdAt(),r.updatedAt());}
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Job submit(long owner,String key,ActionAiQueue.Confirmation input){
        var user=users.lockById(owner);if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");
        if(key==null || !key.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))throw fail(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY");
        var previous=jobs.prior(owner,UUID.fromString(key).toString());
        if(previous==null){
            if(!settings.enabled())throw fail(HttpStatus.CONFLICT,"ACTION_AI_DISABLED");
            if(input==null || input.segmentId()<1 || !input.confirmed())throw fail(HttpStatus.BAD_REQUEST,"ACTION_AI_CONFIRMATION_REQUIRED");
            if(!usage.budget(owner).currentQuote().providerEnabled())throw fail(HttpStatus.CONFLICT,"ACTION_AI_PROVIDER_DISABLED");
        }
        return view(queue.enqueue(owner,key,input));
    }
    public Page page(long owner,long after,int limit){
        owner(owner);if(after<0 || limit<1 || limit>50)throw fail(HttpStatus.BAD_REQUEST,"INVALID_ACTION_AI_JOB_PAGE");
        var rows=jobs.page(owner,after,limit+1);boolean more=rows.size()>limit;var selected=rows.subList(0,Math.min(limit,rows.size()));
        return new Page(selected.stream().map(this::view).toList(),more?selected.getLast().id():null);
    }
    public Detail get(long owner,long id){
        owner(owner);var row=queue.get(owner,id);ActionAiPreviewService.Snapshot frozen;
        try{frozen=queue.frozenInput(owner,id);}catch(ApiException e){if(e.status()!=HttpStatus.CONFLICT)throw e;return new Detail(view(row),"INVALID_SNAPSHOT",null,null);}
        // Own explanation is returned only on explicit detail reads, never in list/submit projections.
        if(!row.state().equals("SUCCEEDED"))return new Detail(view(row),"NOT_CHECKED",frozen.goal(),null);
        try{queue.confirmedInput(row);}catch(ApiException e){if(e.status()!=HttpStatus.NOT_FOUND && e.status()!=HttpStatus.CONFLICT)throw e;return new Detail(view(row),"STALE",frozen.goal(),null);}
        try{return new Detail(view(row),"CURRENT",frozen.goal(),new ActionModelDrafts(json).parse(row.responseText(),frozen.goal(),frozen.sources().stream().map(ReviewDraftSourceMapper.Source::sample).toList()));}
        catch(IllegalArgumentException e){return new Detail(view(row),"INVALID_RESPONSE",frozen.goal(),null);}
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Job cancel(long owner,long id,Long revision){
        owner(owner);if(revision==null || revision<1)throw fail(HttpStatus.BAD_REQUEST,"INVALID_ACTION_AI_JOB_REVISION");
        queue.cancel(owner,id,revision);return view(queue.get(owner,id));
    }
    private static ApiException fail(HttpStatus status,String code){return new ApiException(status,code,"请核对行动提炼能力、练习方向、来源预览、报价及任务状态");}
}

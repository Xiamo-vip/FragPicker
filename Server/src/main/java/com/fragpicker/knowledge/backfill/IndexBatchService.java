package com.fragpicker.knowledge.backfill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.user.UserAccountMapper;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Owner -> batch -> ingestion/manifest -> child task. No inference or external I/O in transactions. */
@Service
@Profile("database")
@Transactional(isolation=Isolation.READ_COMMITTED,timeout=20)
public class IndexBatchService {
    public record Selection(LocalDate fromDate,LocalDate toDate,List<Long> fragmentIds) {}
    public record Change(String expectedState,Long expectedRevision) {}
    public record View(long id,String kind,String state,long revision,LocalDate fromDate,LocalDate toDate,
        IndexBatchMapper.Counts counts,int estimatedAdditionalCloudCost,Long estimatedDurationSeconds,
        String errorCode,LocalDateTime nextAttemptAt,
        LocalDateTime expiresAt,boolean previewExpired,LocalDateTime createdAt,LocalDateTime updatedAt,LocalDateTime completedAt) {}
    public record Page(List<View> items,Long nextAfter) {}
    public record Items(List<IndexBatchMapper.DisplayItem> items,Integer nextAfter) {}
    private static final Set<String> ACTIVE=Set.of("PENDING","RUNNING","PAUSED");
    private static final Set<String> STATES=Set.of("DRAFT","PENDING","RUNNING","PAUSED","COMPLETED","COMPLETED_WITH_ERRORS","CANCELLED");
    private final UserAccountMapper users;
    private final IndexBatchMapper data;
    private final IndexBackfillMapper tasks;
    private final IndexBackfillService backfills;
    private final ObjectMapper json;
    public IndexBatchService(UserAccountMapper users,IndexBatchMapper data,IndexBackfillMapper tasks,
        IndexBackfillService backfills,ObjectMapper json){this.users=users;this.data=data;this.tasks=tasks;this.backfills=backfills;this.json=json;}
    private static ApiException fail(HttpStatus status,String code){return new ApiException(status,code,"请刷新升级批次并核对所选资料");}
    private void owner(long owner){var user=owner>0?users.lockById(owner):null;
        if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");}
    private IndexBatchMapper.Batch batch(long owner,long id){var b=id>0?data.get(owner,id):null;
        if(b==null)throw fail(HttpStatus.NOT_FOUND,"BATCH_NOT_FOUND");return b;}
    private IndexBatchMapper.Batch lock(long owner,long id){owner(owner);batch(owner,id);return data.lock(owner,id);}
    private static String key(String key){
        if(key==null || !key.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))
            throw fail(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY");
        return UUID.fromString(key).toString();
    }
    private static Selection selection(Selection s){
        if(s==null || s.fromDate()==null || s.toDate()==null || s.fromDate().isAfter(s.toDate())
            || s.fromDate().getYear()<1970 || s.toDate().getYear()>9999)throw fail(HttpStatus.BAD_REQUEST,"INVALID_BATCH_RANGE");
        List<Long> ids=s.fragmentIds();
        if(ids!=null){
            if(ids.isEmpty() || ids.size()>1000 || ids.stream().anyMatch(id->id==null || id<=0)
                || new HashSet<>(ids).size()!=ids.size())throw fail(HttpStatus.BAD_REQUEST,"INVALID_BATCH_SELECTION");
            ids=ids.stream().sorted().toList();
        }
        return new Selection(s.fromDate(),s.toDate(),ids);
    }
    public View preview(long owner,String rawKey,Selection raw){
        var selection=selection(raw);String key=key(rawKey);owner(owner);
        var prior=data.prior(owner,key);
        if(prior!=null){
            try{if(!json.readValue(prior.selectionJson(),Selection.class).equals(selection))
                throw fail(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT");}
            catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("Invalid batch selection",invalid);}
            return view(prior);
        }
        var candidates=data.candidates(owner,selection.fromDate(),selection.toDate(),selection.fragmentIds());
        if(candidates.size()>1000)throw fail(HttpStatus.BAD_REQUEST,"BATCH_RANGE_TOO_LARGE");
        if(selection.fragmentIds()!=null && candidates.size()!=selection.fragmentIds().size())
            throw fail(HttpStatus.NOT_FOUND,"BATCH_SELECTION_NOT_FOUND");
        String canonical;
        try{canonical=json.writeValueAsString(selection);}catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException(invalid);}
        data.insert(owner,key,canonical,selection.fromDate(),selection.toDate());long id=data.inserted();int ordinal=0;
        for(var candidate:candidates){String reason=eligible(candidate.status(),candidate.stage(),candidate.modelId(),candidate.backfillId());
            data.item(id,++ordinal,candidate.fragmentId(),reason==null?"QUEUED":"SKIPPED",reason);}
        return view(batch(owner,id));
    }
    private static String eligible(String status,String stage,String model,Long task){
        if(task!=null)return "ACTIVE_TASK";
        if(!"READY".equals(status) || model==null || !Set.of("READY","FAILED").contains(stage==null?"":stage))return "NOT_READY";
        return null;
    }
    private View view(IndexBatchMapper.Batch b){return new View(b.id(),"INDEX",b.state(),b.revision(),b.fromDate(),b.toDate(),data.counts(b.id()),
        0,null,b.errorCode(),Set.of("PENDING","RUNNING").contains(b.state())?b.dueAt():null,
        b.expiresAt(),b.state().equals("DRAFT") && !b.expiresAt().isAfter(data.now()),b.createdAt(),b.updatedAt(),b.completedAt());}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public View get(long owner,long id){return view(batch(owner,id));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page list(long owner,long after,int limit){
        if(after<0 || limit<1 || limit>50)throw fail(HttpStatus.BAD_REQUEST,"INVALID_BATCH_PAGE");
        var rows=data.list(owner,after,limit+1);boolean more=rows.size()>limit;
        var values=rows.subList(0,Math.min(rows.size(),limit)).stream().map(this::view).toList();
        return new Page(values,more?values.getLast().id():null);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Items items(long owner,long id,int after,int limit){
        batch(owner,id);if(after<0 || limit<1 || limit>50)throw fail(HttpStatus.BAD_REQUEST,"INVALID_BATCH_PAGE");
        var rows=data.items(id,after,limit+1);boolean more=rows.size()>limit;
        var values=List.copyOf(rows.subList(0,Math.min(rows.size(),limit)));
        return new Items(values,more?values.getLast().ordinal():null);
    }
    private void validateChange(Change input){
        if(input==null || input.expectedRevision()==null || input.expectedRevision()<0 || !STATES.contains(input.expectedState()==null?"":input.expectedState()))
            throw fail(HttpStatus.BAD_REQUEST,"INVALID_BATCH_CHANGE");
    }
    private void expected(IndexBatchMapper.Batch b,Change input){
        validateChange(input);
        if(!b.state().equals(input.expectedState()) || b.revision()!=input.expectedRevision())throw fail(HttpStatus.CONFLICT,"BATCH_CHANGED");
    }
    private void reserve(long owner,long id){var active=data.active(owner);
        if(active!=null && active!=id)throw fail(HttpStatus.CONFLICT,"BATCH_ALREADY_ACTIVE");}
    public View change(long owner,long id,String action,Change input){
        validateChange(input);
        var b=lock(owner,id);
        // Same destination is idempotent, but never resumes a later-paused or cancelled batch.
        String next=switch(action){case "confirm","resume"->"PENDING";case "pause"->"PAUSED";case "cancel"->"CANCELLED";
            default->throw fail(HttpStatus.BAD_REQUEST,"INVALID_BATCH_CHANGE");};
        if(b.state().equals(next))return view(b);
        if(action.equals("confirm") && !b.state().equals("DRAFT") && !b.state().equals("CANCELLED"))return view(b);
        expected(b,input);
        if(action.equals("confirm")){
            if(!b.state().equals("DRAFT"))throw fail(HttpStatus.CONFLICT,"BATCH_NOT_DRAFT");
            if(!b.expiresAt().isAfter(data.now()))throw fail(HttpStatus.CONFLICT,"BATCH_PREVIEW_EXPIRED");
            if(data.counts(id).queued()>0)reserve(owner,id);
            else next="COMPLETED";
        }else if(action.equals("resume")){
            if(!b.state().equals("PAUSED"))throw fail(HttpStatus.CONFLICT,"BATCH_NOT_ACTIVE");
            reserve(owner,id);controlChild(owner,id,"resume");
        }else if(action.equals("pause")){
            if(!Set.of("PENDING","RUNNING").contains(b.state()))throw fail(HttpStatus.CONFLICT,"BATCH_NOT_ACTIVE");
            controlChild(owner,id,"pause");
        }else{
            if(!b.state().equals("DRAFT") && !ACTIVE.contains(b.state()))throw fail(HttpStatus.CONFLICT,"BATCH_NOT_ACTIVE");
            controlChild(owner,id,"cancel");data.cancelRemaining(id);
        }
        changedState(id,next);return view(batch(owner,id));
    }
    private void controlChild(long owner,long batch,String action){
        var item=data.current(batch);if(item==null)return;
        if(item.fragmentId()==null){finish(item,"SKIPPED",null,"DELETED");return;}
        var target=tasks.target(owner,item.fragmentId());
        var task=item.taskId()==null?null:tasks.lock(owner,item.taskId());
        if(target==null || task==null){finish(item,"SKIPPED",null,"DELETED");return;}
        boolean allowed=action.equals("resume")?task.state().equals("PAUSED"):
            action.equals("pause")?Set.of("PENDING","RUNNING").contains(task.state()):Set.of("PENDING","RUNNING","PAUSED").contains(task.state());
        if(allowed)task=backfills.change(owner,task.id(),action,new IndexBackfillService.Change(task.state(),task.revision()));
        if(Set.of("SUCCEEDED","FAILED","CANCELLED").contains(task.state()))settle(item,task,action.equals("cancel"));
    }
    public View retry(long owner,long id,int ordinal,Change input){
        var b=lock(owner,id);expected(b,input);
        if(b.state().equals("DRAFT") || b.state().equals("CANCELLED"))throw fail(HttpStatus.CONFLICT,"BATCH_NOT_ACTIVE");
        var item=data.itemAt(id,ordinal);if(item==null)throw fail(HttpStatus.NOT_FOUND,"BATCH_ITEM_NOT_FOUND");
        if(!Set.of("FAILED","SKIPPED").contains(item.state()))throw fail(HttpStatus.CONFLICT,"BATCH_ITEM_NOT_RETRYABLE");
        if(item.fragmentId()==null)throw fail(HttpStatus.NOT_FOUND,"FRAGMENT_NOT_FOUND");
        reserve(owner,id);
        if(data.retry(item.id())!=1)throw new IllegalStateException("Batch retry lost");
        if(!ACTIVE.contains(b.state()))changedState(id,"PENDING");else data.changed(id);
        return view(batch(owner,id));
    }
    public void reconcile(long owner,long id){
        var user=users.lockById(owner);if(user==null)return;
        var b=data.lock(owner,id);if(b==null || !Set.of("PENDING","RUNNING").contains(b.state()))return;
        if(!Boolean.TRUE.equals(user.getEnabled())){data.error(id,"BATCH_OWNER_DISABLED");return;}
        data.clearError(id);
        if(b.state().equals("PENDING"))changedState(id,"RUNNING");
        var current=data.current(id);
        if(current!=null){
            if(current.fragmentId()==null)finish(current,"SKIPPED",null,"DELETED");
            else{
                tasks.target(owner,current.fragmentId());
                var task=current.taskId()==null?null:tasks.get(owner,current.taskId());
                if(task==null)finish(current,"SKIPPED",null,"DELETED");
                else if(task.state().equals("PAUSED")){changedState(id,"PAUSED");return;}
                else if(Set.of("PENDING","RUNNING").contains(task.state())){data.delay(id,2);return;}
                else settle(current,task,false);
            }
            data.changed(id);
        }
        var item=data.nextItem(id);
        if(item==null){var counts=data.counts(id);changedState(id,counts.failed()>0?"COMPLETED_WITH_ERRORS":"COMPLETED");return;}
        if(item.fragmentId()==null)finish(item,"SKIPPED",null,"DELETED");
        else{
            var target=tasks.target(owner,item.fragmentId());
            String reason=target==null?"DELETED":eligible(target.status(),target.stage(),target.modelId(),target.backfillId());
            if(reason!=null)finish(item,"SKIPPED",null,reason);
            else{
                String seed="index-batch-v1:"+id+":"+item.ordinal()+":"+item.attempt();
                String key=UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
                var task=backfills.create(owner,key,new IndexBackfillService.Create(item.fragmentId()));
                finish(item,"ACTIVE",task.id(),null);
            }
        }
        data.changed(id);data.delay(id,2);
    }
    public void delay(long owner,long id){
        if(users.lockById(owner)==null)return;var b=data.lock(owner,id);
        if(b!=null && Set.of("PENDING","RUNNING").contains(b.state()))data.error(id,"BATCH_INTERNAL_ERROR");
    }
    private void settle(IndexBatchMapper.Item item,IndexBackfillMapper.Task task,boolean cancelled){
        String state=task.state().equals("SUCCEEDED")?"SUCCEEDED":task.state().equals("CANCELLED") && cancelled?"CANCELLED":"FAILED";
        finish(item,state,task.id(),state.equals("SUCCEEDED")?null:task.errorCode()!=null?task.errorCode():"CHILD_"+task.state());
    }
    private void finish(IndexBatchMapper.Item item,String state,Long task,String reason){
        if(data.finish(item.id(),state,task,reason)!=1)throw new IllegalStateException("Batch item checkpoint lost");
    }
    private void changedState(long id,String state){if(data.state(id,state)!=1)throw new IllegalStateException("Batch state checkpoint lost");}
}

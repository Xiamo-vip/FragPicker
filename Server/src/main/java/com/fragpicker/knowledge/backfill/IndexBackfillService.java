package com.fragpicker.knowledge.backfill;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.user.UserAccountMapper;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
@Transactional(isolation=Isolation.READ_COMMITTED,timeout=10)
public class IndexBackfillService {
    private final UserAccountMapper users;
    private final IndexBackfillMapper data;
    public IndexBackfillService(UserAccountMapper users,IndexBackfillMapper data){this.users=users;this.data=data;}
    public record Create(long fragmentId) {}
    public record Change(String expectedState,Long expectedRevision) {}
    public record Page(List<IndexBackfillMapper.Task> items,Long nextAfter) {}
    private static ApiException fail(HttpStatus status,String code){return new ApiException(status,code,"请刷新升级任务并检查资料状态");}
    private void owner(long owner){var user=owner>0?users.lockById(owner):null;
        if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");}
    private static String key(String key){
        if(key==null || !key.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))
            throw fail(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY");
        return UUID.fromString(key).toString();
    }
    public IndexBackfillMapper.Task create(long owner,String rawKey,Create input){return create(owner,rawKey,input,"MANUAL");}
    public IndexBackfillMapper.Task createVisual(long owner,String rawKey,Create input){return create(owner,rawKey,input,"VISUAL");}
    private IndexBackfillMapper.Task create(long owner,String rawKey,Create input,String origin){
        String key=key(rawKey);
        if(input==null || input.fragmentId()<=0)throw fail(HttpStatus.BAD_REQUEST,"INVALID_BACKFILL");
        owner(owner);
        var prior=data.prior(owner,key);
        if(prior!=null){if(prior.fragmentId()!=input.fragmentId())throw fail(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT");return prior;}
        var target=data.target(owner,input.fragmentId());
        if(target==null)throw fail(HttpStatus.NOT_FOUND,"FRAGMENT_NOT_FOUND");
        if(!"READY".equals(target.status()) || target.modelId()==null || target.backfillId()!=null
                || !Set.of("READY","FAILED").contains(target.stage()))throw fail(HttpStatus.CONFLICT,"BACKFILL_NOT_READY");
        data.insert(owner,input.fragmentId(),key,origin);long id=data.inserted();
        if(data.enqueue(owner,target.jobId(),id)!=1)throw new IllegalStateException("Backfill enqueue lost");
        return data.get(owner,id);
    }
    @Transactional(readOnly=true)
    public IndexBackfillMapper.Task get(long owner,long id){
        var task=id>0?data.get(owner,id):null;if(task==null)throw fail(HttpStatus.NOT_FOUND,"BACKFILL_NOT_FOUND");return task;
    }
    @Transactional(readOnly=true)
    public Page list(long owner,long after,int limit){
        if(after<0 || limit<1 || limit>50)throw fail(HttpStatus.BAD_REQUEST,"INVALID_BACKFILL");
        var rows=data.list(owner,after,limit+1);boolean more=rows.size()>limit;
        var items=List.copyOf(rows.subList(0,Math.min(limit,rows.size())));
        return new Page(items,more?items.getLast().id():null);
    }
    public IndexBackfillMapper.Task change(long owner,long id,String action,Change input){
        if(input==null || input.expectedRevision()==null || input.expectedRevision()<0 || input.expectedState()==null || !Set.of("PENDING","RUNNING","PAUSED","SUCCEEDED","FAILED","CANCELLED").contains(input.expectedState()))
            throw fail(HttpStatus.BAD_REQUEST,"INVALID_BACKFILL");
        owner(owner);var snapshot=get(owner,id);
        var target=data.target(owner,snapshot.fragmentId());
        var current=data.lock(owner,id);if(target==null || current==null)throw fail(HttpStatus.NOT_FOUND,"BACKFILL_NOT_FOUND");
        String next=switch(action){case "pause"->"PAUSED";case "resume"->"PENDING";case "cancel"->"CANCELLED";default->throw fail(HttpStatus.BAD_REQUEST,"INVALID_BACKFILL");};
        if(current.state().equals(next))return current;
        if(!current.state().equals(input.expectedState()) || current.revision()!=input.expectedRevision())throw fail(HttpStatus.CONFLICT,"BACKFILL_CHANGED");
        boolean resumable=action.equals("resume") && current.state().equals("PAUSED");
        boolean stoppable=!action.equals("resume") && Set.of("PENDING","RUNNING","PAUSED").contains(current.state());
        if(!resumable && !stoppable || !Objects.equals(target.backfillId(),id))throw fail(HttpStatus.CONFLICT,"BACKFILL_NOT_ACTIVE");
        int changed=resumable?data.resume(owner,target.jobId(),id):data.stop(owner,target.jobId(),id,next.equals("PAUSED"));
        if(changed!=1 || data.state(id,next,null)!=1)throw new IllegalStateException("Backfill transition lost");
        return data.get(owner,id);
    }
}

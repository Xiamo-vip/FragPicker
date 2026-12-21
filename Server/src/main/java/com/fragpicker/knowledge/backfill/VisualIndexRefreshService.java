package com.fragpicker.knowledge.backfill;

import com.fragpicker.user.UserAccountMapper;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Metadata only. Owner -> ingestion/manifest -> outbox -> task; never run inference in this transaction. */
@Service
@Profile("database")
@Transactional(isolation=Isolation.READ_COMMITTED,timeout=10)
public class VisualIndexRefreshService {
    private final UserAccountMapper users;
    private final VisualIndexRefreshMapper data;
    private final IndexBackfillMapper jobs;
    private final IndexBackfillService backfills;
    public VisualIndexRefreshService(UserAccountMapper users,VisualIndexRefreshMapper data,IndexBackfillMapper jobs,IndexBackfillService backfills){
        this.users=users;this.data=data;this.jobs=jobs;this.backfills=backfills;
    }
    public void reconcile(long owner,long video){
        var user=users.lockById(owner);if(user==null)return;
        var target=jobs.target(owner,video);var queue=data.lock(owner,video);
        if(queue==null || queue.revision()<=queue.handledRevision())return;
        if(!Boolean.TRUE.equals(user.getEnabled()) || target==null){done(owner,video,queue,null,"UNAVAILABLE");return;}
        if(!"READY".equals(target.status()) || target.modelId()==null){done(owner,video,queue,queue.observedTaskId(),"NOT_READY");return;}
        var visual=data.visual(owner,video);
        if(visual==null){done(owner,video,queue,queue.observedTaskId(),"NO_VISUAL");return;}
        if(data.missing(owner,video)==0){done(owner,video,queue,queue.observedTaskId(),"COVERED");return;}
        if(queue.observedTaskId()!=null){
            var observed=jobs.get(owner,queue.observedTaskId());
            if(observed!=null && Set.of("PAUSED","CANCELLED","FAILED").contains(observed.state())){
                done(owner,video,queue,observed.id(),"HELD_"+observed.state());return;
            }
        }
        String seed="visual-index-v1:"+owner+":"+video+":"+visual.sourceSha256()+":"+visual.updatedAt();
        String key=UUID.nameUUIDFromBytes(seed.getBytes(StandardCharsets.UTF_8)).toString();
        var prior=jobs.prior(owner,key);
        if(prior!=null){done(owner,video,queue,prior.id(),"TASK_"+prior.state());return;}
        if(target.backfillId()!=null){
            var active=jobs.get(owner,target.backfillId());
            if(active==null)throw new IllegalStateException("Missing active index task");
            if(active.state().equals("PAUSED")){done(owner,video,queue,active.id(),"HELD_PAUSED");return;}
            if(data.defer(owner,video,queue.revision(),active.id(),5,"WAIT_TASK")!=1)throw new IllegalStateException("Refresh deferral lost");
            return;
        }
        if(!Set.of("READY","FAILED").contains(target.stage())){done(owner,video,queue,queue.observedTaskId(),"NOT_READY");return;}
        var task=backfills.createVisual(owner,key,new IndexBackfillService.Create(video));
        done(owner,video,queue,task.id(),"QUEUED");
    }
    public void delay(long owner,long video){
        if(users.lockById(owner)==null)return;
        jobs.target(owner,video);var queue=data.lock(owner,video);
        if(queue!=null && queue.revision()>queue.handledRevision())
            data.defer(owner,video,queue.revision(),queue.observedTaskId(),30,"REFRESH_INTERNAL_ERROR");
    }
    private void done(long owner,long video,VisualIndexRefreshMapper.Queue queue,Long task,String reason){
        if(data.done(owner,video,queue.revision(),task,reason)!=1)throw new IllegalStateException("Refresh checkpoint lost");
    }
}

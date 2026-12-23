package com.fragpicker.ingestion.framebackfill;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.integration.visual.VisualClient;
import com.fragpicker.integration.visual.VisualProperties;
import com.fragpicker.knowledge.index.VectorCodec;
import com.fragpicker.user.UserAccountMapper;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.ingestion.framebackfill.FrameEmbeddingMapper.*;

@Service @Profile("database")
@Transactional(isolation=Isolation.READ_COMMITTED,timeout=10)
public class FrameEmbeddingService {
    public static final String MODEL="chinese-clip-vit-base-patch16:int8:f26904860903e70e050b8f48255e5f48401816e9:v1";
    public record Create(long fragmentId,boolean confirmed) {}
    public record Change(long expectedRevision,Long expectedControlRevision) {
        public Change(long expectedRevision){this(expectedRevision,null);}
    }
    public record Snapshot(long atMs,String sha256) {}
    public record View(long id,long fragmentId,String modelVersion,String state,long revision,long controlRevision,int completedFrames,int totalFrames,String errorCode) {}
    public record Page(List<View> items,Long nextAfter) {}
    private final FrameEmbeddingMapper data; private final UserAccountMapper users; private final ObjectMapper json;
    private final VisualProperties visual; private final boolean enabled;
    public FrameEmbeddingService(FrameEmbeddingMapper data,UserAccountMapper users,ObjectMapper json,VisualProperties visual,
        @Value("${fragpicker.ingestion.visual-embedding-worker.enabled:false}") boolean enabled){
        this.data=data;this.users=users;this.json=json;this.visual=visual;this.enabled=enabled;
    }
    static ApiException fail(HttpStatus status,String code){return new ApiException(status,code,"请刷新关键帧升级任务并核对所选视频");}
    private void owner(long owner){var u=owner>0?users.lockById(owner):null;if(u==null || !Boolean.TRUE.equals(u.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");}
    private static View view(Job j){return new View(j.id(),j.fragmentId(),j.modelVersion(),j.state(),j.revision(),j.controlRevision(),j.nextIndex(),j.totalFrames(),j.errorCode());}
    public View create(long owner,String key,Create input){
        if(input==null || input.fragmentId()<=0 || !input.confirmed())throw fail(HttpStatus.BAD_REQUEST,"FRAME_UPGRADE_CONFIRMATION_REQUIRED");
        try{if(!UUID.fromString(key).toString().equals(key))throw new IllegalArgumentException();}catch(Exception e){throw fail(HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY");}
        owner(owner);
        var prior=data.prior(owner,key);
        if(prior!=null){if(prior.fragmentId()!=input.fragmentId())throw fail(HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT");return view(prior);}
        if(!enabled || !visual.enabled() || !visual.semantic())throw fail(HttpStatus.SERVICE_UNAVAILABLE,"FRAME_UPGRADE_DISABLED");
        if(data.target(owner,input.fragmentId())==null)throw fail(HttpStatus.NOT_FOUND,"FRAGMENT_NOT_FOUND");
        if(data.active(owner,input.fragmentId())>0)throw fail(HttpStatus.CONFLICT,"FRAME_UPGRADE_ACTIVE");
        var frames=data.frames(owner,input.fragmentId());
        if(frames.isEmpty() || frames.size()>60)throw fail(HttpStatus.CONFLICT,"FRAME_UPGRADE_NO_FRAMES");
        try{data.insert(owner,input.fragmentId(),key,MODEL,frames.size(),json.writeValueAsString(frames.stream().map(f->new Snapshot(f.atMs(),f.sha256())).toList()));}
        catch(com.fasterxml.jackson.core.JsonProcessingException e){throw new IllegalStateException(e);}
        return view(data.get(owner,data.inserted()));
    }
    @Transactional(readOnly=true) public View get(long owner,long id){var j=data.get(owner,id);if(j==null)throw fail(HttpStatus.NOT_FOUND,"FRAME_UPGRADE_NOT_FOUND");return view(j);}
    @Transactional(readOnly=true) public Page page(long owner,long after,int limit){
        if(after<0 || limit<1 || limit>50)throw fail(HttpStatus.BAD_REQUEST,"INVALID_FRAME_UPGRADE_PAGE");
        var rows=data.page(owner,after,limit+1);var items=rows.stream().limit(limit).map(FrameEmbeddingService::view).toList();
        return new Page(items,rows.size()>limit?items.getLast().id():null);
    }
    public View change(long owner,long id,String action,Change input){
        owner(owner);var j=data.lock(owner,id);if(j==null)throw fail(HttpStatus.NOT_FOUND,"FRAME_UPGRADE_NOT_FOUND");
        if(input==null || (input.expectedControlRevision()==null ? j.revision()!=input.expectedRevision()
                : input.expectedControlRevision()<1 || j.controlRevision()!=input.expectedControlRevision()))throw fail(HttpStatus.CONFLICT,"FRAME_UPGRADE_CHANGED");
        String next=switch(action){case "pause"->"PAUSED";case "resume","retry"->"PENDING";case "cancel"->"CANCELLED";default->throw fail(HttpStatus.BAD_REQUEST,"INVALID_FRAME_UPGRADE_ACTION");};
        boolean allowed=switch(action){case "pause"->Set.of("PENDING","RUNNING").contains(j.state());case "resume"->j.state().equals("PAUSED");case "retry"->j.state().equals("FAILED");case "cancel"->Set.of("PENDING","RUNNING","PAUSED","FAILED").contains(j.state());default->false;};
        if(!allowed)throw fail(HttpStatus.CONFLICT,"FRAME_UPGRADE_CHANGED");
        if(next.equals("PENDING") && (!enabled || !visual.enabled() || !visual.semantic()))throw fail(HttpStatus.SERVICE_UNAVAILABLE,"FRAME_UPGRADE_DISABLED");
        if(action.equals("retry") && data.active(owner,j.fragmentId())>0)throw fail(HttpStatus.CONFLICT,"FRAME_UPGRADE_ACTIVE");
        if(next.equals("PENDING") && !j.modelVersion().equals(MODEL))throw fail(HttpStatus.CONFLICT,"FRAME_UPGRADE_MODEL_CHANGED");
        if(action.equals("retry"))data.resetAttempts(j.id());
        data.control(id);data.state(id,next,null,0);return view(data.get(owner,id));
    }
    public Job claim(){var j=data.next();if(j==null)return null;
        if(j.attempts()>=3){data.state(j.id(),"FAILED","FRAME_UPGRADE_LEASE_EXHAUSTED",0);return null;}
        data.claim(j.id(),UUID.randomUUID().toString());return data.get(j.userId(),j.id());
    }
    @Transactional(readOnly=true) public Frame frame(Job job){
        var u=users.selectById(job.userId());if(u==null || !Boolean.TRUE.equals(u.getEnabled()))return null;
        var snapshots=snapshots(job);if(job.nextIndex()>=snapshots.size())throw new IllegalStateException("Invalid frame progress");
        var expected=snapshots.get(job.nextIndex());
        return data.frames(job.userId(),job.fragmentId()).stream().filter(f->f.atMs()==expected.atMs() && f.sha256().equals(expected.sha256())).findFirst().orElse(null);
    }
    private List<Snapshot> snapshots(Job j){try{return json.readValue(j.snapshotJson(),new TypeReference<List<Snapshot>>(){});}catch(Exception e){throw new IllegalStateException("Invalid frame snapshot");}}
    public boolean complete(Job lease,VisualClient.Embedding vector){
        owner(lease.userId());if(data.target(lease.userId(),lease.fragmentId())==null)return false;
        var j=data.lock(lease.userId(),lease.id());
        if(j==null || !j.state().equals("RUNNING") || !Objects.equals(j.leaseToken(),lease.leaseToken()))return false;
        if(vector==null || vector.status()!=VisualClient.Status.OK || !j.modelVersion().equals(vector.model()))throw new IllegalArgumentException("Frame model mismatch");
        var f=frame(j);if(f==null){data.state(j.id(),"FAILED","FRAME_UPGRADE_SOURCE_CHANGED",0);return false;}
        data.write(j,f.atMs(),VectorCodec.encode(vector.vector()));
        if(data.advance(j.id(),j.leaseToken(),j.nextIndex()+1==j.totalFrames()?"SUCCEEDED":"PENDING")!=1)
            throw new IllegalStateException("Expired frame checkpoint");
        return true;
    }
    public void failure(Job lease,String code,boolean retryable){
        var j=data.lock(lease.userId(),lease.id());
        if(j==null || !j.state().equals("RUNNING") || !Objects.equals(j.leaseToken(),lease.leaseToken()))return;
        if(code==null || !code.matches("[A-Z0-9_]{1,64}"))code="FRAME_UPGRADE_FAILED";
        data.state(j.id(),retryable && j.attempts()<3?"PENDING":"FAILED",code,30*j.attempts());
    }
}

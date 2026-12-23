package com.fragpicker.ingestion.framebackfill;

import com.fragpicker.integration.oss.OssMediaStorage;
import com.fragpicker.integration.visual.*;
import com.fragpicker.knowledge.index.VectorCodec;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component @Profile("database")
@ConditionalOnProperty(prefix="fragpicker.ingestion.visual-embedding-worker",name="enabled",havingValue="true")
public class FrameEmbeddingWorker {
    private final FrameEmbeddingService jobs;private final OssMediaStorage storage;private final VisualClient client;
    private final ScheduledExecutorService executor=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("frame-embedding-backfill").factory());
    public FrameEmbeddingWorker(FrameEmbeddingService jobs,OssMediaStorage storage,VisualClient client,VisualProperties visual){
        if(!visual.enabled() || !visual.semantic())throw new IllegalStateException("Frame upgrade requires local semantic integration");
        this.jobs=jobs;this.storage=storage;this.client=client;
    }
    @PostConstruct void start(){executor.scheduleWithFixedDelay(()->{try{runOnce();}catch(Exception e){org.slf4j.LoggerFactory.getLogger(getClass()).warn("Frame upgrade poll failed: {}",e.getClass().getSimpleName());}},2,1,TimeUnit.SECONDS);}
    @PreDestroy void stop(){executor.shutdownNow();}
    public boolean runOnce(){
        var job=jobs.claim();if(job==null)return false;
        try{
            var frame=jobs.frame(job);
            if(frame==null){jobs.failure(job,"FRAME_UPGRADE_SOURCE_CHANGED",false);return true;}
            VisualClient.Embedding vector=null;
            if(job.modelVersion().equals(frame.currentModel()) && frame.currentVector()!=null){
                try{vector=new VisualClient.Embedding(VisualClient.Status.OK,frame.currentModel(),VectorCodec.decode(frame.currentVector()));}
                catch(RuntimeException invalid){/* Recompute corrupt legacy vectors from the verified owned JPEG. */}
            }
            if(vector==null){
                byte[] jpeg=storage.exportFrame(job.userId(),job.fragmentId(),frame.bucket(),frame.objectKey(),frame.sizeBytes(),frame.sha256());
                vector=client.embedImage(jpeg);
            }
            jobs.complete(job,vector);
        }catch(VisualClient.Failure e){jobs.failure(job,"FRAME_UPGRADE_MODEL_UNAVAILABLE",e.retryable());}
        catch(com.fragpicker.integration.oss.OssStorageFailure e){jobs.failure(job,"FRAME_UPGRADE_MEDIA_UNAVAILABLE",e.retryable());}
        catch(Exception e){jobs.failure(job,"FRAME_UPGRADE_FAILED",false);}
        return true;
    }
}

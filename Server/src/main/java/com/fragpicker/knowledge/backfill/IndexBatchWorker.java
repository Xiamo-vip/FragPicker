package com.fragpicker.knowledge.backfill;

import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("database")
@ConditionalOnProperty(prefix="fragpicker.knowledge.index",name="enabled",havingValue="true")
public class IndexBatchWorker {
    private static final Logger log=LoggerFactory.getLogger(IndexBatchWorker.class);
    private final IndexBatchMapper data;
    private final IndexBatchService service;
    public IndexBatchWorker(IndexBatchMapper data,IndexBatchService service){this.data=data;this.service=service;}
    @Scheduled(fixedDelayString="${fragpicker.knowledge.index.poll-delay:2s}",initialDelayString="${fragpicker.knowledge.index.poll-delay:2s}")
    public void poll(){try{runOnce();}catch(RuntimeException failure){log.warn("Index batch poll failed ({})",failure.getClass().getSimpleName());}}
    public boolean runOnce(){
        var next=data.next();if(next==null)return false;
        try{service.reconcile(next.userId(),next.id());}
        catch(RuntimeException failure){
            log.warn("Index batch reconciliation failed ({})",failure.getClass().getSimpleName());
            service.delay(next.userId(),next.id());
        }
        return true;
    }
}

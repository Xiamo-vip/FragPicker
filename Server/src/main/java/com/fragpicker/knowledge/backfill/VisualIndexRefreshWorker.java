package com.fragpicker.knowledge.backfill;

import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Profile("database")
@ConditionalOnProperty(prefix="fragpicker.knowledge.index",name="enabled",havingValue="true")
@ConditionalOnExpression("${fragpicker.knowledge.index.refresh-visual-enabled:true}")
public class VisualIndexRefreshWorker {
    private static final Logger log=LoggerFactory.getLogger(VisualIndexRefreshWorker.class);
    private final VisualIndexRefreshMapper data;
    private final VisualIndexRefreshService service;
    public VisualIndexRefreshWorker(VisualIndexRefreshMapper data,VisualIndexRefreshService service){this.data=data;this.service=service;}
    @Scheduled(fixedDelayString="${fragpicker.knowledge.index.poll-delay:2s}",initialDelayString="${fragpicker.knowledge.index.poll-delay:2s}")
    public void poll(){try{runOnce();}catch(RuntimeException failure){log.warn("Visual index refresh poll failed ({})",failure.getClass().getSimpleName());}}
    public boolean runOnce(){
        var item=data.next();if(item==null)return false;
        try{service.reconcile(item.owner(),item.video());}
        catch(RuntimeException failure){
            log.warn("Visual index refresh failed ({})",failure.getClass().getSimpleName());
            service.delay(item.owner(),item.video());
        }
        return true;
    }
}

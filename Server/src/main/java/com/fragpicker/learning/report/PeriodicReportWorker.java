package com.fragpicker.learning.report;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.*;

@Configuration(proxyBeanMethods=false)
@Profile("database")
@EnableScheduling
@ConditionalOnProperty(prefix="fragpicker.reports",name="enabled",havingValue="true",matchIfMissing=true)
public class PeriodicReportWorker {
    private final PeriodicReportExecutor executor;private final PeriodicReportScheduler scheduler;private final PeriodicReportSettings settings;
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(PeriodicReportWorker.class);
    public PeriodicReportWorker(PeriodicReportExecutor executor,PeriodicReportScheduler scheduler,PeriodicReportSettings settings){this.executor=executor;this.scheduler=scheduler;this.settings=settings;}
    @Scheduled(fixedDelayString="${fragpicker.reports.poll-delay:30s}",initialDelayString="${fragpicker.reports.poll-delay:30s}")
    public void runOnce(){for(int i=0;i<settings.batchSize();i++){try{scheduler.discoverOne();}catch(RuntimeException e){LOG.warn("Periodic report account scan deferred");}try{executor.reconcileOnce();}catch(RuntimeException e){LOG.warn("Periodic report freshness scan deferred");}try{executor.runOnce();}catch(RuntimeException e){LOG.warn("Periodic report execution deferred");}}}
}

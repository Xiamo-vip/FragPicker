package com.fragpicker.export;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.*;
import org.springframework.scheduling.annotation.*;

@Configuration(proxyBeanMethods=false) @Profile("database") @EnableScheduling
@ConditionalOnProperty(prefix="fragpicker.exports",name="enabled",havingValue="true",matchIfMissing=true)
public class ExportWorker {
 private final ExportJobs jobs;private final ExportExecutor executor;
 public ExportWorker(ExportJobs jobs,ExportExecutor executor){this.jobs=jobs;this.executor=executor;}
 @Scheduled(fixedDelayString="${fragpicker.exports.poll-delay:5s}",initialDelayString="${fragpicker.exports.poll-delay:5s}")
 public void runOnce(){try{jobs.expire();executor.runOnce();}catch(RuntimeException e){org.slf4j.LoggerFactory.getLogger(ExportWorker.class).warn("Portable export processing deferred");}}
}

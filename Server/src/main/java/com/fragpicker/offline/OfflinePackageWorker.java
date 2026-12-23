package com.fragpicker.offline;

import com.fragpicker.common.api.ApiException;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.concurrent.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

@Component @Profile("database")
public class OfflinePackageWorker {
    private final OfflinePackageJobs jobs;private final OfflinePackageContent content;private final OfflinePackageCodec codec;private final Clock clock;
    public OfflinePackageWorker(OfflinePackageJobs jobs,OfflinePackageContent content,OfflinePackageCodec codec,Clock clock){this.jobs=jobs;this.content=content;this.codec=codec;this.clock=clock;}
    public boolean runOnce(){var item=jobs.claim();if(item.isEmpty())return false;var lease=item.get();try{var snapshot=content.snapshot(lease.owner(),lease.selection());if(!snapshot.source().fingerprint().equals(lease.fingerprint()))throw OfflinePackageProtocol.error(org.springframework.http.HttpStatus.CONFLICT,"OFFLINE_SOURCE_CHANGED");long end=System.nanoTime()+900_000_000_000L;var bundle=codec.build(lease.owner(),lease.id(),lease.selection(),snapshot,clock.instant(),()->{if(System.nanoTime()>=end)throw OfflinePackageProtocol.error(org.springframework.http.HttpStatus.REQUEST_TIMEOUT,"OFFLINE_TIMEOUT");return jobs.renew(lease);});jobs.complete(lease,bundle);}catch(RuntimeException e){jobs.failed(lease,e instanceof ApiException a?a.code():"OFFLINE_BUILD_FAILED");}return true;}
    @Component @Profile("database") @ConditionalOnProperty(prefix="fragpicker.offline-packages",name="enabled",havingValue="true",matchIfMissing=true)
    public static class Runner {
        private final OfflinePackageJobs jobs;private final OfflinePackageWorker worker;private final OfflinePackageSettings settings;
        private final ScheduledExecutorService executor=Executors.newSingleThreadScheduledExecutor(Thread.ofPlatform().daemon().name("offline-package-worker").factory());
        public Runner(OfflinePackageJobs jobs,OfflinePackageWorker worker,OfflinePackageSettings settings){this.jobs=jobs;this.worker=worker;this.settings=settings;}
        @PostConstruct void start(){executor.scheduleWithFixedDelay(()->{try{jobs.expire();worker.runOnce();}catch(RuntimeException e){org.slf4j.LoggerFactory.getLogger(Runner.class).warn("Offline package processing deferred");}},settings.pollDelay().toMillis(),settings.pollDelay().toMillis(),TimeUnit.MILLISECONDS);}
        @PreDestroy void stop(){executor.shutdownNow();}
    }
}

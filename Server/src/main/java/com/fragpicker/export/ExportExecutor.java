package com.fragpicker.export;

import com.fragpicker.common.api.ApiException;
import java.time.Clock;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service @Profile("database")
public class ExportExecutor {
 private final ExportJobs jobs;private final ExportContent content;private final ExportRenderer renderer;private final Clock clock;
 public ExportExecutor(ExportJobs jobs,ExportContent content,ExportRenderer renderer,Clock clock){this.jobs=jobs;this.content=content;this.renderer=renderer;this.clock=clock;}
 public boolean runOnce(){var next=jobs.claim();if(next.isEmpty())return false;var lease=next.get();try{var capture=content.capture(lease.owner(),lease.selection());if(!capture.fingerprint().equals(lease.fingerprint()))throw ExportProtocol.error(org.springframework.http.HttpStatus.CONFLICT,"EXPORT_SOURCE_CHANGED");long deadline=System.nanoTime()+java.time.Duration.ofMinutes(15).toNanos();var bytes=renderer.render(lease.owner(),capture,lease.format(),clock.instant(),()->{if(System.nanoTime()>=deadline)throw ExportProtocol.error(org.springframework.http.HttpStatus.REQUEST_TIMEOUT,"EXPORT_TIMEOUT");return jobs.renew(lease);});return jobs.complete(lease,bytes);}catch(RuntimeException e){jobs.failed(lease,e instanceof ApiException a?a.code():"EXPORT_BUILD_FAILED");return false;}}
}

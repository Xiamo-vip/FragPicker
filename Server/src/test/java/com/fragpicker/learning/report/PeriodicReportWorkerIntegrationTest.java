package com.fragpicker.learning.report;

import java.time.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;

/** Executes the actual @Scheduled worker through Spring; local facts only, no provider or push fixture. */
class PeriodicReportWorkerIntegrationTest extends PeriodicReportFixture {
    @Autowired PeriodicReportWorker worker;
    @DynamicPropertySource static void worker(DynamicPropertyRegistry r){r.add("fragpicker.reports.enabled",()->true);r.add("fragpicker.reports.poll-delay",()->"1s");r.add("fragpicker.reports.account-scan-delay",()->"1s");r.add("fragpicker.reports.check-delay",()->"1s");}
    @Test void actualScheduledTickDiscoversAndBuildsClosedWeekWithoutManualExecutorCall()throws Exception{
        time.tick(Instant.parse("2024-01-08T00:00:00Z"));var f=fixture();
        long until=System.nanoTime()+Duration.ofSeconds(25).toNanos();PeriodicReportMapper.Row row=null;
        while(System.nanoTime()<until){row=data.window(f.owner(),"WEEK",JAN);if(row!=null && row.state().equals("SUCCEEDED"))break;Thread.sleep(100);}
        assertThat(row).isNotNull();assertThat(row.state()).isEqualTo("SUCCEEDED");var result=reports.get(f.owner(),row.id());assertThat(result.evidenceStatus()).isEqualTo("CURRENT");assertThat(result.facts().counts().collectedVideos()).isOne();assertThat(result.report().creationOrigin()).isEqualTo("SCHEDULE");assertThat(count("model_usage",f.owner())).isZero();assertThat(count("review_events",f.owner())).isZero();
    }
}

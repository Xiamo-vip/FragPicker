package com.fragpicker.learning.report;

import java.time.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

@Service
@Profile("database")
public class PeriodicReportExecutor {
    private final PeriodicReportQueue queue;private final GrowthFactsService facts;private final ReportSnapshot codec;
    public PeriodicReportExecutor(PeriodicReportQueue queue,GrowthFactsService facts,ReportSnapshot codec){this.queue=queue;this.facts=facts;this.codec=codec;}
    public boolean runOnce(){var claim=queue.claim();if(claim.isEmpty())return false;var lease=claim.get();try{var live=facts.get(lease.owner(),lease.kind(),ReportSnapshot.anchor(lease.start()));return queue.complete(lease,codec.capture(live));}catch(RuntimeException e){queue.failed(lease);return false;}}
    public boolean reconcileOnce(){var row=queue.reserveCheck();if(row==null)return false;try{queue.window(row);var live=facts.get(row.userId(),row.periodKind(),ReportSnapshot.anchor(row.startDate()));return queue.refreshIfChanged(row,codec.capture(live));}catch(RuntimeException e){return false;}}
}

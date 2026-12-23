package com.fragpicker.learning.report;

import java.time.LocalDate;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Read-only, bounded projection. No task, model, export, playback or learning-event write dependencies. */
@Service
@Profile("database")
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=30)
public class PeriodicReportToolReader {
    public static final String VERSION="PERIODIC_REPORT_TOOL_V1";
    private static final List<String> LIMITS=List.of(
        "RETAINED_RECORDS_NOT_LIFETIME_TOTALS",
        "REVIEW_AND_SELF_REPORTED_PRACTICE_NOT_WATCH_TIME_OR_MASTERY",
        "COLLECTED_REVIEW_COHORT_NOT_VIEW_RATE",
        "DUPLICATE_RESOURCE_SUBMISSIONS_NOT_SEMANTIC_DUPLICATION",
        "NO_PERSONAL_TEXT_DAILY_ROWS_OR_VIDEO_RANKING_EXPORTED",
        "NO_CROSS_PERIOD_TREND_WITHOUT_MULTIPLE_VERIFIED_PERIODS",
        "READ_ONLY_NO_BUILD_CANCEL_BACKFILL_OR_SECOND_MODEL_CALL",
        "TOOL_FACTS_NOT_SEMANTIC_VERIFICATION_OF_MODEL_EXPLANATIONS");
    public record Aggregates(GrowthFactsService.Counts counts,GrowthFactsService.Ratio collectedReviewCohort,
        GrowthFactsService.Ratio duplicateResourceSubmissions,List<GrowthFactsService.Unavailable> unavailable){
        public Aggregates{unavailable=List.copyOf(unavailable);}
        @Override public String toString(){return "ReportToolAggregates[REDACTED]";}
    }
    public record View(String version,String status,String jobState,String period,String startDate,String endExclusive,
        String businessZone,Long reportId,Long reportRevision,String verifiedAt,Boolean provisional,String scope,
        Aggregates data,List<String> limitations,boolean modelInvoked,boolean writesPerformed){
        public View{limitations=List.copyOf(limitations);}
        @Override public String toString(){return "ReportToolView[REDACTED]";}
    }
    /** Server-only stamp, never serialized into the tool response or accepted as a model argument. */
    public record Proof(long reportId,long revision,String fingerprint){
        public Proof{if(reportId<1 || revision<1 || fingerprint==null || !fingerprint.matches("[a-f0-9]{64}"))throw new IllegalArgumentException();}
        @Override public String toString(){return "ReportToolProof[REDACTED]";}
    }
    public record Observation(View view,Proof proof){@Override public String toString(){return "ReportToolObservation[REDACTED]";}}
    private final PeriodicReportService reports;private final ReportSnapshot snapshots;
    public PeriodicReportToolReader(PeriodicReportService reports,ReportSnapshot snapshots){this.reports=reports;this.snapshots=snapshots;}
    public Observation read(long owner,String period,String date){
        if(period==null || !Set.of("WEEK","MONTH","YEAR").contains(period))throw new IllegalArgumentException();
        LocalDate anchor=null;
        if(date!=null){if(!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))throw new IllegalArgumentException();anchor=LocalDate.parse(date);}
        var window=reports.lookup(owner,period,anchor);var row=window.report();
        if(row==null)return new Observation(view(window,"NOT_CREATED",null,null,null,null),null);
        var detail=reports.get(owner,row.id());
        if(!detail.report().period().equals(window.period()) || !detail.report().startDate().equals(window.startDate()) || !detail.report().endExclusive().equals(window.endExclusive()))return new Observation(view(window,"INVALID_WINDOW",detail.report(),null,null,null),null);
        var facts=detail.facts();
        if(!"CURRENT".equals(detail.evidenceStatus()))return new Observation(view(window,detail.evidenceStatus(),detail.report(),null,null,null),null);
        if(facts==null || detail.verifiedAt()==null || !ReportSnapshot.VERSION.equals(detail.report().version()))throw new IllegalStateException("Report facts unavailable");
        var proof=new Proof(row.id(),detail.report().revision(),snapshots.capture(facts).fingerprint());
        var values=new Aggregates(facts.counts(),facts.collectedReviewCohort(),facts.duplicateResourceSubmissions(),facts.unavailable());
        return new Observation(view(window,"CURRENT",detail.report(),detail.verifiedAt().toString(),facts.provisional(),values),proof);
    }
    private View view(PeriodicReportService.Lookup window,String status,PeriodicReportService.Meta row,String verified,Boolean provisional,Aggregates values){
        return new View(VERSION,status,row==null?null:row.state(),window.period(),window.startDate().toString(),window.endExclusive().toString(),ReportPeriod.ZONE.getId(),
            row==null?null:row.id(),row==null?null:row.revision(),verified,provisional,"RETAINED_RECORDS_AT_READ_TIME_NOT_LIFETIME_TOTALS",values,LIMITS,false,false);
    }
    public boolean current(long owner,Proof proof){
        if(proof==null)return false;
        var detail=reports.get(owner,proof.reportId());
        return "CURRENT".equals(detail.evidenceStatus()) && detail.facts()!=null && detail.report().revision()==proof.revision()
            && proof.fingerprint().equals(snapshots.capture(detail.facts()).fingerprint());
    }
}

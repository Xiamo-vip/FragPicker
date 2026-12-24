package com.fragpicker.learning.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Live aggregate projection: does not require/build a periodic report, grade a card or call a model. */
@Service
@Profile("database")
@Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,propagation=Propagation.REQUIRES_NEW,timeout=30)
public class LearningProgressToolReader {
    public static final String VERSION="LEARNING_PROGRESS_TOOL_V1";
    private static final List<String> LIMITS=List.of(
        "RETAINED_RECORDS_NOT_LIFETIME_TOTALS",
        "PERIOD_ACTIVITY_AND_CURRENT_REVIEW_QUEUE_HAVE_DIFFERENT_TIME_SCOPES",
        "UNGRADED_CURRENT_REVISION_NOT_PROOF_NEVER_REVIEWED",
        "DUE_NOW_INCLUDES_UNGRADED_CURRENT_REVISIONS_NOT_DAILY_COMPLETION_RATE",
        "REVIEW_RATINGS_AND_SELF_REPORTED_PRACTICE_NOT_MASTERY_OR_WATCH_DURATION",
        "NO_KNOWLEDGE_COVERAGE_OR_PERSONAL_ABILITY_INFERRED",
        "READ_ONLY_NO_GENERATION_GRADING_SCHEDULING_OR_SECOND_MODEL_CALL",
        "AGGREGATE_FRESHNESS_CHECK_NOT_SEMANTIC_VERIFICATION_OF_MODEL_PROSE");
    public record Data(GrowthFactsService.Counts periodActivity,GrowthFactsService.Ratio collectedReviewCohort,
        LearningProgressMapper.Queue currentReviewQueue,List<GrowthFactsService.Unavailable> unavailable) {
        public Data { unavailable=List.copyOf(unavailable); }
        @Override public String toString(){return "LearningProgressData[REDACTED]";}
    }
    public record View(String version,String status,String period,String startDate,String endExclusive,String businessZone,
        String observedAt,boolean provisional,String activityScope,String queueScope,Data data,List<String> limitations,
        boolean modelInvoked,boolean writesPerformed) {
        public View { limitations=List.copyOf(limitations); }
        @Override public String toString(){return "LearningProgressView[REDACTED]";}
    }
    /** Server-only, never an input/output of the model tool. */
    public record Proof(String period,String startDate,String fingerprint) {
        public Proof { if(!Set.of("WEEK","MONTH","YEAR").contains(period) || startDate==null
            || fingerprint==null || !fingerprint.matches("[a-f0-9]{64}"))throw new IllegalArgumentException();LocalDate.parse(startDate); }
        @Override public String toString(){return "LearningProgressProof[REDACTED]";}
    }
    public record Observation(View view,Proof proof) {
        @Override public String toString(){return "LearningProgressObservation[REDACTED]";}
    }
    private final GrowthFactsService facts;
    private final LearningProgressMapper data;
    private final ObjectMapper json;
    public LearningProgressToolReader(GrowthFactsService facts,LearningProgressMapper data,ObjectMapper json) {
        this.facts=facts;this.data=data;this.json=json.copy();
    }
    public Observation read(long owner,String period,String date) {
        if(owner<1 || period==null || !Set.of("WEEK","MONTH","YEAR").contains(period))throw new IllegalArgumentException();
        LocalDate anchor=null;
        if(date!=null) { if(!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}"))throw new IllegalArgumentException();anchor=LocalDate.parse(date); }
        // GrowthFactsService also checks the authenticated user's existence/enabled state and future dates.
        var f=facts.get(owner,period,anchor);
        var queue=Objects.requireNonNull(data.queue(owner,LocalDateTime.ofInstant(f.observedAt(),ZoneOffset.UTC)));
        var values=new Data(f.counts(),f.collectedReviewCohort(),queue,f.unavailable());
        var view=new View(VERSION,"CURRENT",f.period(),f.startDate().toString(),f.endExclusive().toString(),f.businessZone(),
            f.observedAt().toString(),f.provisional(),f.scope(),"CURRENT_RETAINED_CARDS_AT_OBSERVED_AT_NOT_HISTORICAL_PERIOD_QUEUE",
            values,LIMITS,false,false);
        return new Observation(view,new Proof(f.period(),f.startDate().toString(),fingerprint(view)));
    }
    public boolean current(long owner,Proof proof) {
        if(proof==null)return false;
        return proof.fingerprint().equals(read(owner,proof.period(),proof.startDate()).proof().fingerprint());
    }
    private String fingerprint(View view) {
        try {
            // Exclude read clock alone: unchanged aggregates do not become stale on every millisecond.
            var canonical=List.of(view.version(),view.period(),view.startDate(),view.endExclusive(),view.businessZone(),
                view.provisional(),view.activityScope(),view.queueScope(),view.data());
            byte[] payload=json.writeValueAsString(canonical).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(payload));
        } catch(Exception invalid) { throw new IllegalStateException("Cannot verify learning progress snapshot"); }
    }
}

package com.fragpicker.learning.plan;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.review.ReviewCardService.ExactLong;
import com.fragpicker.review.ReviewDraftSourceMapper.Source;
import java.time.LocalDate;
import java.util.List;

/** Public evidence-bearing draft; persisted steps contain references only, never copied source text. */
public final class LearningPlan {
    private LearningPlan() {}
    public static final String VERSION="EVIDENCE_TIMEBOX_V1";
    public record Request(@JsonDeserialize(using=ExactLong.class) Long topicId,String goal,
            @JsonDeserialize(using=ExactLong.class) Long days,@JsonDeserialize(using=ExactLong.class) Long dailyMinutes,
            LocalDate startDate,@JsonDeserialize(contentUsing=ExactLong.class) List<Long> videoIds,
            @JsonDeserialize(contentUsing=ExactLong.class) List<Long> requiredConceptIds) {
        @Override public String toString(){return "LearningPlanRequest[REDACTED]";}
    }
    public record Confirm(String requestKey,Request request,String inputFingerprint,@JsonDeserialize(using=com.fragpicker.review.ReviewGenerationJobController.ExactBoolean.class)Boolean confirmed) {
        @Override public String toString(){return "LearningPlanConfirm[REDACTED]";}
    }
    public record Concept(long id,String name) {}
    public record Quiz(long cardId,long revision,String kind,String question) {
        @Override public String toString(){return "PlanQuiz[card="+cardId+"]";}
    }
    public record Material(String key,Long segmentId,long fragmentId,long startMs,long endMs,String sourceVersion,
                           String title,List<Concept> concepts,List<Source> evidence,Quiz quiz) {
        public Material{if(key==null || key.isBlank() || fragmentId<1 || segmentId!=null && segmentId<1 || startMs<0 || endMs<startMs || sourceVersion==null || title==null)throw new IllegalArgumentException("Invalid learning source");concepts=List.copyOf(concepts);evidence=List.copyOf(evidence);}
        @Override public String toString(){return "PlanMaterial[key="+key+"]";}
    }
    public record Prerequisite(long prerequisite,long target,long fragmentId,String sourceKind,long sourceOrdinal,
                               long startMs,long endMs,String quote,String sourceHash,String origin,long revision) {
        @Override public String toString(){return "PlanPrerequisite[REDACTED]";}
    }
    public record Issue(String code,String materialKey,Long conceptId,String detail) {}
    public record StepSpec(int ordinal,int day,String kind,String materialKey,int estimatedSeconds,Long cardId) {}
    public record Day(int number,LocalDate date,int budgetSeconds,int estimatedSeconds,List<String> objectives,List<StepSpec> steps) {
        public Day{objectives=List.copyOf(objectives);steps=List.copyOf(steps);}
    }
    public record Draft(String version,Request request,String topicName,long topicRevision,String status,String inputFingerprint,
                        String scope,String interpretation,boolean relationReviewRequired,boolean fsrsChanged,
                        List<Material> materials,List<Prerequisite> prerequisites,List<Day> days,List<Issue> issues) {
        public Draft{materials=List.copyOf(materials);prerequisites=List.copyOf(prerequisites);days=List.copyOf(days);issues=List.copyOf(issues);}
        public Draft fingerprint(String hash){return new Draft(version,request,topicName,topicRevision,status,hash,scope,interpretation,relationReviewRequired,fsrsChanged,materials,prerequisites,days,issues);}
        @Override public String toString(){return "LearningPlanDraft[status="+status+"]";}
    }
}

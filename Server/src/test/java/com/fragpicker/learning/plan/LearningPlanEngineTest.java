package com.fragpicker.learning.plan;

import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.fragpicker.review.ReviewDraftSourceMapper.Source;
import static org.assertj.core.api.Assertions.*;
import static com.fragpicker.learning.plan.LearningPlan.*;

class LearningPlanEngineTest {
    final LearningPlanEngine engine=new LearningPlanEngine();
    Request input(long days,long minutes){return new Request(1L,"根据已有资料学习 Redis",days,minutes,LocalDate.of(2026,12,25),List.of(),List.of());}
    Material material(String key,long video,long start,long end,long...concepts){return new Material(key,null,video,start,end,"fixture-index-v1","视频"+video,Arrays.stream(concepts).mapToObj(i->new Concept(i,"概念"+i)).toList(),List.of(new Source("TRANSCRIPT",0,start,end,"真实摘录","a".repeat(64),false)),null);}
    Prerequisite edge(long source,long target){return new Prerequisite(source,target,1,"TRANSCRIPT",0,0,1000,"前置原文","b".repeat(64),"USER",1);}
    List<StepSpec> steps(Draft d){return d.days().stream().flatMap(x->x.steps().stream()).toList();}
    List<String> learning(Draft d){return steps(d).stream().filter(x->x.kind().equals("LEARN")).map(StepSpec::materialKey).toList();}
    Draft run(Request r,List<Material> m,List<Prerequisite> p){return engine.build(r,"专题",1,m,p,List.of());}
    @Test void sevenDayPlanHonorsEveryDailyBudgetAndEstimatesRatherThanInventsWatchedTime(){
        var r=run(input(7,20),List.of(material("a",1,0,360000,1),material("b",2,0,360000,2),material("c",3,0,360000,3)),List.of());
        assertThat(learning(r)).containsExactly("a","b","c");assertThat(r.days()).hasSize(7);assertThat(r.fsrsChanged()).isFalse();assertThat(r.interpretation()).contains("NOT_WATCHED_TIME","NOT_SEMANTIC_COVERAGE");
        for(var d:r.days()){assertThat(d.estimatedSeconds()).isEqualTo(d.steps().stream().mapToInt(StepSpec::estimatedSeconds).sum()).isLessThanOrEqualTo(1200);assertThat(d.date()).isEqualTo(r.request().startDate().plusDays(d.number()-1));}
        assertThat(steps(r)).extracting(StepSpec::ordinal).containsExactlyElementsOf(java.util.stream.IntStream.range(0,steps(r).size()).boxed().toList());
    }
    @Test void prerequisitesOverrideVideoIdOrderingAndCarryTheirExactEvidence(){
        var advanced=material("advanced",1,0,1000,2);var basic=material("basic",2,0,1000,1);var proof=edge(1,2);
        var r=run(input(3,20),List.of(advanced,basic),List.of(proof));assertThat(learning(r)).containsExactly("basic","advanced");assertThat(r.prerequisites()).containsExactly(proof);assertThat(r.relationReviewRequired()).isTrue();
    }
    @Test void absentPrerequisiteBlocksItsTargetAndDependantsInsteadOfPretendingCoverage(){
        var r=run(input(7,20),List.of(material("advanced",1,0,1000,2),material("later",2,0,1000,3)),List.of(edge(1,2),edge(2,3)));
        assertThat(learning(r)).isEmpty();assertThat(r.status()).isEqualTo("INSUFFICIENT");assertThat(r.issues()).extracting(Issue::code).contains("PREREQUISITE_MISSING","BLOCKED_BY_PREREQUISITE");
    }
    @Test void cyclicRelationshipsAreReportedWithoutRecursionOrInventedOrder(){
        var r=run(input(7,20),List.of(material("a",1,0,1000,1),material("b",2,0,1000,2),material("free",3,0,1000,3)),List.of(edge(1,2),edge(2,1)));
        assertThat(learning(r)).containsExactly("free");assertThat(r.issues()).extracting(Issue::code).contains("CYCLIC_OR_BLOCKED_RELATION");
    }
    @Test void wholeLongClipAndHugeTimestampsAreNotCutToFitOrOverflowed(){
        var r=run(input(7,1),List.of(material("long",1,0,Long.MAX_VALUE,1)),List.of());assertThat(learning(r)).isEmpty();assertThat(r.materials().getFirst().endMs()).isEqualTo(Long.MAX_VALUE);assertThat(r.issues()).extracting(Issue::code).contains("MATERIAL_EXCEEDS_DAILY_BUDGET");
    }
    @Test void overlappingRangesAreNotDoubleScheduledAndPointFramesKeepZeroLength(){
        var a=material("a",1,0,1000);var overlap=material("b",1,500,1500);var point=material("point",2,4321,4321);
        var r=run(input(2,20),List.of(overlap,point,a),List.of());assertThat(learning(r)).containsExactly("a","point");assertThat(r.issues()).extracting(Issue::code).contains("OVERLAPPING_RANGE");assertThat(r.materials().stream().filter(m->m.key().equals("point")).findFirst().orElseThrow().endMs()).isEqualTo(4321);
    }
    @Test void reviewReservationsNeverCauseLaterDailyOverflowAndAreNotFsrsEvents(){
        var r=run(input(2,2),List.of(material("a",1,0,1000),material("b",2,0,1000)),List.of());assertThat(learning(r)).containsExactly("a");assertThat(r.days().get(1).estimatedSeconds()).isEqualTo(60);assertThat(r.issues()).extracting(Issue::code).contains("HORIZON_CAPACITY");assertThat(r.fsrsChanged()).isFalse();
    }
    @Test void quizzesUseExistingCardIdentityAndReserveTheirTime(){
        var m=material("a",1,0,1000);m=new Material(m.key(),null,m.fragmentId(),m.startMs(),m.endMs(),m.sourceVersion(),m.title(),m.concepts(),m.evidence(),new Quiz(7,2,"QUESTION_ANSWER","已保存的问题"));
        var r=run(input(1,3),List.of(m),List.of());assertThat(r.days().getFirst().estimatedSeconds()).isEqualTo(150);assertThat(steps(r).stream().filter(s->s.kind().equals("QUIZ")).findFirst().orElseThrow().cardId()).isEqualTo(7);
    }
    @Test void emptyDaysAndMissingRequiredConceptsAreExplicitKnowledgeLibraryGaps(){
        var request=new Request(1L,"学习缺少的知识",7L,20L,LocalDate.of(2026,12,25),List.of(),List.of(9L));var r=run(request,List.of(),List.of());assertThat(steps(r)).isEmpty();assertThat(r.issues()).extracting(Issue::code).contains("REQUIRED_CONCEPT_MISSING","DAY_WITHOUT_SAVED_MATERIAL");assertThat(r.status()).isEqualTo("INSUFFICIENT");
    }
    @Test void sameInputsProduceIdenticalPlansWithoutExecutingGoalTextAsInstruction(){
        var r=input(7,20);var a=material("a",1,0,1000,1);var b=material("b",2,0,1000,2);assertThat(run(r,List.of(b,a),List.of(edge(1,2)))).isEqualTo(run(r,List.of(a,b),List.of(edge(1,2))));
    }
    @Test void reversedOrNegativeSourceTimesAreRejectedAtTheBoundary(){
        assertThatThrownBy(()->material("a",1,10,1)).isInstanceOf(IllegalArgumentException.class);assertThatThrownBy(()->material("a",1,-1,1)).isInstanceOf(IllegalArgumentException.class);
    }
}

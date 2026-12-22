package com.fragpicker.learning.plan;

import java.util.*;
import static com.fragpicker.learning.plan.LearningPlan.*;

/** Deterministic scheduling of supplied evidence, not a semantic curriculum or a mastery estimator. */
public final class LearningPlanEngine {
    private static final Comparator<Material> ORDER=Comparator.comparingLong(Material::fragmentId).thenComparingLong(Material::startMs).thenComparing(Material::key);
    public Draft build(Request input,String topic,long revision,List<Material> supplied,List<Prerequisite> relations,List<Issue> initial) {
        int days=Math.toIntExact(input.days()),budget=Math.toIntExact(input.dailyMinutes()*60);
        var issues=new ArrayList<>(initial);var materials=new ArrayList<Material>();
        for(var m:supplied.stream().sorted(ORDER).toList()) {
            if(materials.stream().anyMatch(a->a.fragmentId()==m.fragmentId() && overlap(a,m)))
                issues.add(new Issue("OVERLAPPING_RANGE",m.key(),null,"重叠时间范围未重复安排，不表示知识内容相同"));
            else materials.add(m);
        }
        var byKey=new LinkedHashMap<String,Material>();for(var m:materials)byKey.put(m.key(),m);
        var providers=new TreeMap<Long,List<Material>>();for(var m:materials)for(var c:m.concepts())providers.computeIfAbsent(c.id(),x->new ArrayList<>()).add(m);
        for(long wanted:input.requiredConceptIds())if(!providers.containsKey(wanted))issues.add(new Issue("REQUIRED_CONCEPT_MISSING",null,wanted,"所选资料未覆盖指定概念，不推断用户个人能力"));
        var dependencies=new LinkedHashMap<String,Set<String>>();var blocked=new HashSet<String>();
        for(var m:materials) {
            var needs=new LinkedHashSet<String>();dependencies.put(m.key(),needs);
            if(cost(m)>budget){blocked.add(m.key());issues.add(new Issue("MATERIAL_EXCEEDS_DAILY_BUDGET",m.key(),null,"原片段与回忆/测验估时超过每日上限，请选择更短片段；不自动截断原句"));}
            var ids=m.concepts().stream().map(Concept::id).toList();
            for(var edge:relations)if(ids.contains(edge.target()) && !ids.contains(edge.prerequisite())) {
                var choices=providers.get(edge.prerequisite());
                if(choices==null || choices.isEmpty()){blocked.add(m.key());issues.add(new Issue("PREREQUISITE_MISSING",m.key(),edge.prerequisite(),"知识关系提示缺少前置资料，关系本身仍需人工核对"));}
                else needs.add(choices.getFirst().key());
            }
        }
        boolean changed;
        do {changed=false;for(var m:materials)if(!blocked.contains(m.key()) && dependencies.get(m.key()).stream().anyMatch(blocked::contains)){blocked.add(m.key());issues.add(new Issue("BLOCKED_BY_PREREQUISITE",m.key(),null,"前置片段未能安排"));changed=true;}}while(changed);
        var sorted=new ArrayList<Material>();var seen=new HashSet<String>();
        while(true){var next=materials.stream().filter(m->!blocked.contains(m.key()) && !seen.contains(m.key()) && seen.containsAll(dependencies.get(m.key()))).findFirst();if(next.isEmpty())break;seen.add(next.get().key());sorted.add(next.get());}
        for(var m:materials)if(!blocked.contains(m.key()) && !seen.contains(m.key())){blocked.add(m.key());issues.add(new Issue("CYCLIC_OR_BLOCKED_RELATION",m.key(),null,"前置关系存在环或受环影响，请先核对星图关系"));}
        var slots=new ArrayList<List<StepSpec>>();int[] used=new int[days];for(int i=0;i<days;i++)slots.add(new ArrayList<>());
        var scheduled=new HashSet<String>();int ordinal=0;
        for(int day=0;day<days;day++) {
            long remaining=sorted.stream().filter(m->!scheduled.contains(m.key())).mapToLong(this::cost).sum();long target=(remaining+days-day-1)/(days-day);long today=0;
            for(var m:sorted) {
                if(scheduled.contains(m.key()) || !scheduled.containsAll(dependencies.get(m.key())))continue;
                int cost=Math.toIntExact(cost(m));if(used[day]+cost>budget)continue;
                if(day<days-1 && today>=target && today>0)break;
                int study=Math.toIntExact(Math.max(30,seconds(m)));slots.get(day).add(new StepSpec(ordinal++,day+1,"LEARN",m.key(),study,null));
                slots.get(day).add(new StepSpec(ordinal++,day+1,"RECALL",m.key(),60,null));
                if(m.quiz()!=null)slots.get(day).add(new StepSpec(ordinal++,day+1,"QUIZ",m.key(),60,m.quiz().cardId()));
                else issues.add(new Issue("QUIZ_NOT_AVAILABLE",m.key(),null,"该片段暂无当前有效的复习卡，先用自己的话复述并对照原文"));
                used[day]+=cost;today+=cost;scheduled.add(m.key());
                for(int offset:new int[]{1,3})if(day+offset<days) {
                    if(used[day+offset]+60<=budget){slots.get(day+offset).add(new StepSpec(ordinal++,day+offset+1,"REVIEW",m.key(),60,null));used[day+offset]+=60;}
                    else issues.add(new Issue("REVIEW_BUDGET_UNAVAILABLE",m.key(),null,"周期内建议回顾的时长无法放入当日预算，未擅自超时"));
                }
            }
        }
        for(var m:sorted)if(!scheduled.contains(m.key()))issues.add(new Issue("HORIZON_CAPACITY",m.key(),null,"当前天数与时长容纳不下这段资料及其前置安排"));
        if(!scheduled.isEmpty())issues.add(new Issue("REVIEW_AFTER_HORIZON",null,null,"计划外的后续复习请沿用现有 FSRS 或另行安排；本计划不修改记忆调度"));
        var output=new ArrayList<Day>();for(int i=0;i<days;i++) {
            var steps=slots.get(i);var objectives=new LinkedHashSet<String>();
            for(var s:steps)if(s.kind().equals("LEARN")){var m=byKey.get(s.materialKey());if(m.concepts().isEmpty())objectives.add("回看："+m.title());else m.concepts().forEach(c->objectives.add(c.name()));}
            if(steps.isEmpty())issues.add(new Issue("DAY_WITHOUT_SAVED_MATERIAL",null,null,"第"+(i+1)+"天暂无可安排资料，不补造视频或学习成果"));
            output.add(new Day(i+1,input.startDate().plusDays(i),budget,used[i],List.copyOf(objectives),steps));
        }
        // Ordinals describe actual calendar/within-day order, not insertion order of future reminders.
        int sequence=0;var normalized=new ArrayList<Day>();for(var d:output){var steps=new ArrayList<StepSpec>();for(var s:d.steps())steps.add(new StepSpec(sequence++,s.day(),s.kind(),s.materialKey(),s.estimatedSeconds(),s.cardId()));normalized.add(new Day(d.number(),d.date(),d.budgetSeconds(),d.estimatedSeconds(),d.objectives(),steps));}
        String status=scheduled.isEmpty()?"INSUFFICIENT":issues.stream().anyMatch(x->!Set.of("REVIEW_AFTER_HORIZON","QUIZ_NOT_AVAILABLE").contains(x.code()))?"READY_WITH_GAPS":"READY";
        return new Draft(VERSION,input,topic,revision,status,null,"SAVED_FIRST_INDEX_FALLBACK_MAX_3_TRANSCRIPT_3_OCR_500_CHARS_NOT_EXHAUSTIVE",
                "ESTIMATED_TIME_NOT_WATCHED_TIME;GOAL_LABEL_NOT_SEMANTIC_COVERAGE;COMPLETION_NOT_MASTERY",!relations.isEmpty(),false,materials,relations,normalized,issues);
    }
    private long seconds(Material m){long ms=m.endMs()-m.startMs();return ms/1000+(ms%1000==0?0:1);}
    private long cost(Material m){return Math.max(30,seconds(m))+60+(m.quiz()==null?0:60);}
    private boolean overlap(Material a,Material b){if(a.startMs()==a.endMs())return b.startMs()==b.endMs()?a.startMs()==b.startMs():a.startMs()>=b.startMs() && a.startMs()<b.endMs();if(b.startMs()==b.endMs())return b.startMs()>=a.startMs() && b.startMs()<a.endMs();return a.startMs()<b.endMs() && b.startMs()<a.endMs();}
}

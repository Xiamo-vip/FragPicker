package com.fragpicker.learning.plan;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.review.ReviewCardService.ExactLong;
import com.fragpicker.user.UserAccountMapper;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.learning.plan.LearningPlan.*;
import static com.fragpicker.learning.plan.LearningPlanPreviewService.*;

@Service
@Profile("database")
public class LearningPlanService {
    public record Plan(long id,long topicId,String goal,LocalDate startDate,int days,int dailySeconds,
                       int originalSteps,int currentSteps,long completedSteps,long revision,LocalDateTime createdAt,LocalDateTime updatedAt,String interpretation) {
        @Override public String toString(){return "LearningPlan[id="+id+"]";}
    }
    public record Detail(Plan plan,Request request,String evidenceStatus,Draft draft,List<LearningPlanMapper.Step> steps) {}
    public record Created(Detail detail,boolean reused) {}
    public record Page(List<Plan> items,Long nextBefore) {}
    public record Complete(String eventId,@JsonDeserialize(using=ExactLong.class) Long revision,@JsonDeserialize(using=com.fragpicker.review.ReviewGenerationJobController.ExactBoolean.class)Boolean completed) {}
    public record Completed(Detail detail,boolean reused,boolean applied) {}
    private final LearningPlanMapper data;private final LearningPlanPreviewService previews;private final UserAccountMapper users;
    public LearningPlanService(LearningPlanMapper data,LearningPlanPreviewService previews,UserAccountMapper users){this.data=data;this.previews=previews;this.users=users;}
    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=30)
    public Created create(long owner,Confirm input) {
        if(input==null || !Boolean.TRUE.equals(input.confirmed()) || input.request()==null || input.request().startDate()==null
            || input.inputFingerprint()==null || !input.inputFingerprint().matches("[a-f0-9]{64}"))throw invalid();
        String key=key(input.requestKey());Request request=previews.normalize(input.request());String requestHash=previews.hash(List.of(request,input.inputFingerprint()));
        owner(owner);var prior=data.byRequest(owner,key);
        if(prior!=null){if(!prior.requestHash().equals(requestHash))throw conflict("PLAN_REQUEST_REUSED");if(prior.deleted())throw fail(HttpStatus.GONE,"LEARNING_PLAN_DELETED","计划已删除，不会重新创建");return new Created(detail(owner,prior),true);}
        var draft=previews.preview(owner,request);
        if(!draft.inputFingerprint().equals(input.inputFingerprint()))throw conflict("PLAN_SOURCES_CHANGED");
        if(draft.status().equals("INSUFFICIENT"))throw fail(HttpStatus.CONFLICT,"PLAN_HAS_NO_MATERIAL","当前资料不足以安排学习，请先补充资料或调整范围");
        var steps=draft.days().stream().flatMap(d->d.steps().stream()).toList();if(steps.isEmpty() || steps.size()>600)throw invalid();
        data.insert(owner,request.topicId(),key,requestHash,draft.inputFingerprint(),previews.encode(request),VERSION,request.startDate(),Math.toIntExact(request.days()),Math.toIntExact(request.dailyMinutes()*60),steps.size());
        var row=Objects.requireNonNull(data.byRequest(owner,key));var byKey=new HashMap<String,Material>();draft.materials().forEach(m->byKey.put(m.key(),m));
        for(var step:steps)data.insertStep(owner,row.id(),step,Objects.requireNonNull(byKey.get(step.materialKey())));
        return new Created(new Detail(view(row,request,data.steps(owner,row.id())),request,"CURRENT",draft,data.steps(owner,row.id())),false);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=30)
    public Detail get(long owner,long id){return detail(owner,existing(owner,id,false));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page page(long owner,Long topic,Long before,int limit) {
        if(topic!=null && topic<1 || before!=null && before<1 || limit<1 || limit>50)throw invalid();
        var rows=data.page(owner,topic,before,limit+1);var items=rows.stream().limit(limit).map(r->view(r,previews.decode(r.requestJson()),data.steps(owner,r.id()))).toList();
        return new Page(items,rows.size()>limit?items.getLast().id():null);
    }
    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=30)
    public Completed complete(long owner,long plan,long stepId,Complete input) {
        if(input==null || input.revision()==null || input.revision()<1 || input.completed()==null || stepId<1)throw invalid();
        String key=key(input.eventId());owner(owner);var row=existing(owner,plan,true);var step=data.findStep(owner,plan,stepId);if(step==null)throw missing();
        var prior=data.findEvent(owner,key);
        if(prior!=null){if(prior.stepId()!=stepId || prior.expectedRevision()!=input.revision() || prior.completed()!=input.completed())throw conflict("PLAN_EVENT_REUSED");return new Completed(detail(owner,row),true,prior.applied());}
        if(row.revision()!=input.revision())throw conflict("LEARNING_PLAN_CHANGED");
        var detail=detail(owner,row);if(!detail.evidenceStatus().equals("CURRENT"))throw conflict("PLAN_SOURCES_CHANGED");
        boolean changed=step.completed()!=input.completed();
        if(changed){data.complete(owner,plan,stepId,input.completed());data.touch(owner,plan);}
        data.insertEvent(owner,key,stepId,input.revision(),input.completed(),changed);
        return new Completed(detail(owner,existing(owner,plan,false)),false,changed);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void delete(long owner,long id,Long revision) {
        if(revision==null || revision<1)throw invalid();owner(owner);
        if(id<1)throw invalid();var row=data.lock(owner,id);if(row==null)throw missing();
        if(row.deleted()){if(revision!=row.revision() && revision!=row.revision()-1)throw conflict("LEARNING_PLAN_CHANGED");return;}
        if(revision!=row.revision())throw conflict("LEARNING_PLAN_CHANGED");data.clear(owner,id);data.tombstone(owner,id);
    }
    private Detail detail(long owner,LearningPlanMapper.Row row) {
        var request=previews.decode(row.requestJson());var steps=data.steps(owner,row.id());var view=view(row,request,steps);
        if(!VERSION.equals(row.algorithmVersion()))return new Detail(view,request,"UNSUPPORTED_VERSION",null,steps);
        Draft draft;
        try{draft=previews.preview(owner,request);}catch(ApiException missing){return new Detail(view,request,"STALE",null,steps);}
        if(!row.inputHash().equals(draft.inputFingerprint()) || steps.size()!=row.originalStepCount())return new Detail(view,request,"STALE",null,steps);
        var expected=draft.days().stream().flatMap(d->d.steps().stream()).toList();
        if(expected.size()!=steps.size())return new Detail(view,request,"STALE",null,steps);
        for(int i=0;i<steps.size();i++){var a=steps.get(i);var b=expected.get(i);var material=draft.materials().stream().filter(m->m.key().equals(b.materialKey())).findFirst().orElse(null);if(material==null || a.fragmentId()!=material.fragmentId() || !Objects.equals(a.segmentId(),material.segmentId()) || a.ordinal()!=b.ordinal() || a.dayNo()!=b.day() || !a.stepKind().equals(b.kind()) || !a.materialKey().equals(b.materialKey()) || a.estimatedSeconds()!=b.estimatedSeconds() || !Objects.equals(a.cardId(),b.cardId()))return new Detail(view,request,"STALE",null,steps);}
        return new Detail(view,request,"CURRENT",draft,steps);
    }
    private Plan view(LearningPlanMapper.Row row,Request request,List<LearningPlanMapper.Step> steps){return new Plan(row.id(),row.topicId(),request.goal(),row.startDate(),row.days(),row.dailySeconds(),row.originalStepCount(),steps.size(),steps.stream().filter(LearningPlanMapper.Step::completed).count(),row.revision(),row.createdAt(),row.updatedAt(),"SELF_REPORTED_STEPS_NOT_MASTERY_OR_WATCHED_TIME");}
    private LearningPlanMapper.Row existing(long owner,long id,boolean lock){if(id<1)throw invalid();var r=lock?data.lock(owner,id):data.get(owner,id);if(r==null || r.deleted())throw missing();return r;}
    private void owner(long owner){var user=owner>0?users.lockById(owner):null;if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");}
    private String key(String value){try{if(value==null || !UUID.fromString(value).toString().equals(value))throw invalid();return value;}catch(IllegalArgumentException e){throw invalid();}}
    private ApiException missing(){return fail(HttpStatus.NOT_FOUND,"LEARNING_PLAN_UNAVAILABLE","学习计划或步骤不可用");}
    private ApiException conflict(String code){return fail(HttpStatus.CONFLICT,code,"计划、来源或请求已变化，请刷新核对，不自动覆盖");}
}

package com.fragpicker.learning.action;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.review.ReviewCardService.ExactLong;
import com.fragpicker.review.ReviewGenerationJobController.ExactBoolean;
import com.fragpicker.review.ReviewDraftSourceMapper;
import com.fragpicker.user.UserAccountMapper;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.learning.action.ActionRules.*;

/** Second, per-candidate user consent creates a task; generation never writes practice actions or events. */
@Service
@Profile("database")
public class ActionAiApprovalService {
    public record Approval(String requestKey,@JsonDeserialize(using=ExactLong.class)Long jobRevision,
        @JsonDeserialize(using=ExactLong.class)Long candidateIndex,String editedTitle,String editedDescription,
        LocalDate dueDate,@JsonDeserialize(using=ExactBoolean.class)Boolean confirmed){
        @Override public String toString(){return "ActionAiApproval[REDACTED]";}
    }
    private record Payload(String kind,long job,long revision,long index,String title,String description,LocalDate due){
        @Override public String toString(){return "ActionAiApprovalPayload[REDACTED]";}
    }
    private final UserAccountMapper users;private final ActionAiMapper jobs;private final ActionAiQueue inputs;
    private final ActionMapper data;private final ActionService actions;private final ActionSourceService sources;private final ObjectMapper json;private final Clock clock;
    public ActionAiApprovalService(UserAccountMapper users,ActionAiMapper jobs,ActionAiQueue inputs,ActionMapper data,ActionService actions,ActionSourceService sources,ObjectMapper json,Clock clock){this.users=users;this.jobs=jobs;this.inputs=inputs;this.data=data;this.actions=actions;this.sources=sources;this.json=json;this.clock=clock;}
    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=30)
    public ActionService.Created approve(long owner,long jobId,Approval input){
        positive(jobId);if(input==null || input.candidateIndex()==null || input.candidateIndex()<0 || input.candidateIndex()>4)throw invalid();confirmed(input.confirmed());String key=key(input.requestKey());
        var payload=new Payload("MODEL_ACTION_APPROVAL",jobId,positive(input.jobRevision()),input.candidateIndex(),input.editedTitle()==null?null:text(input.editedTitle(),200,true),input.editedDescription()==null?null:text(input.editedDescription(),2000,false),date(input.dueDate()));String hash=sources.hash(payload);
        var user=owner>0?users.lockById(owner):null;if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");
        var prior=data.byRequest(owner,key);
        if(prior!=null){if(!prior.requestHash().equals(hash))throw conflict("ACTION_REQUEST_REUSED");if(prior.deletedAt()!=null)throw fail(HttpStatus.GONE,"ACTION_DELETED","实践任务已删除，不会重新创建");return new ActionService.Created(actions.get(owner,prior.id()),true);}
        var job=jobs.lock(owner,jobId);if(job==null)throw fail(HttpStatus.NOT_FOUND,"ACTION_AI_JOB_UNAVAILABLE","行动草案不可用");
        if(!job.state().equals("SUCCEEDED") || !job.callState().equals("RESPONSE_SAVED") || job.revision()!=payload.revision() || !ActionModelDrafts.VERSION.equals(job.algorithmVersion()))throw conflict("ACTION_AI_JOB_CHANGED");
        var frozen=inputs.confirmedInput(job);var source=sources.preview(owner,job.segmentId());if(!source.inputFingerprint().equals(frozen.sourceFingerprint()))throw conflict("ACTION_SOURCE_CHANGED");
        ActionModelDrafts.Result parsed;
        try{parsed=new ActionModelDrafts(json).parse(job.responseText(),frozen.goal(),frozen.sources().stream().map(ReviewDraftSourceMapper.Source::sample).toList());}catch(IllegalArgumentException e){throw conflict("ACTION_AI_RESPONSE_INVALID");}
        if(payload.index()>=parsed.items().size())throw invalid();var candidate=parsed.items().get(Math.toIntExact(payload.index()));
        String title=text(payload.title()==null?candidate.title():payload.title(),200,true);
        String defaults=(candidate.conditions().isEmpty()?"":"适用条件（模型提议，需核对）：\n- "+String.join("\n- ",candidate.conditions())+"\n\n")+"实践步骤（待核对）：\n"+candidate.description();
        String description=text(payload.description()==null?defaults:payload.description(),2000,false);
        String fingerprint=sources.hash(List.of(ActionModelDrafts.VERSION,job.id(),job.inputHash(),candidate));
        var now=LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MILLIS),ZoneOffset.UTC);
        data.insertModelAction(owner,key,hash,source,title,description,payload.due(),ActionModelDrafts.VERSION,candidate.index(),fingerprint,now);
        var row=Objects.requireNonNull(data.byRequest(owner,key));data.insertModelOrigin(owner,row.id(),source,job.id(),job.revision(),candidate.index(),fingerprint,now);
        return new ActionService.Created(actions.get(owner,row.id()),false);
    }
}

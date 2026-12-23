package com.fragpicker.learning.action;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.review.ReviewCardService.ExactLong;
import com.fragpicker.review.ReviewGenerationJobController.ExactBoolean;
import com.fragpicker.user.UserAccountMapper;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.learning.action.ActionRules.*;

/** Local deterministic candidates + explicit per-candidate approval. No model, provider, queue or usage dependency. */
@Service
@Profile("database")
public class ActionSuggestionService {
    public record Capability(boolean enabled,String algorithmVersion,String mode,int maxCandidates,
        boolean modelInvoked,boolean cloudGenerationAvailable,boolean confirmationRequired,boolean reviewRequired){}
    public record Approval(String requestKey,@JsonDeserialize(using=ExactLong.class)Long segmentId,String inputFingerprint,
        String algorithmVersion,@JsonDeserialize(using=ExactLong.class)Long candidateIndex,String candidateFingerprint,
        String editedTitle,String editedDescription,LocalDate dueDate,@JsonDeserialize(using=ExactBoolean.class)Boolean confirmed){
        @Override public String toString(){return "ActionSuggestionApproval[REDACTED]";}
    }
    private record Payload(String kind,long segment,String source,String version,long index,String candidate,String title,String description,LocalDate due){
        @Override public String toString(){return "ActionSuggestionPayload[REDACTED]";}
    }
    private final ActionMapper data;private final UserAccountMapper users;private final ActionSourceService sources;
    private final ActionService actions;private final Clock clock;private final boolean enabled;
    public ActionSuggestionService(ActionMapper data,UserAccountMapper users,ActionSourceService sources,ActionService actions,Clock clock,
        @Value("${ACTION_LOCAL_SUGGESTIONS_ENABLED:true}")boolean enabled){this.data=data;this.users=users;this.sources=sources;this.actions=actions;this.clock=clock;this.enabled=enabled;}
    public Capability capabilities(){return new Capability(enabled,ActionSuggestions.VERSION,"LOCAL_LITERAL_RULES_NO_MODEL",5,false,false,true,true);}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=20)
    public ActionSuggestions.Batch preview(long owner,long segment){sources.enabled(owner);if(!enabled)throw disabled();return extract(sources.preview(owner,positive(segment)));}
    private ActionSuggestions.Batch extract(ActionSourceService.Preview input){
        var batch=new ActionSuggestions().extract(input);
        return batch.items(batch.items().stream().map(c->c.fingerprint(sources.hash(List.of(ActionSuggestions.VERSION,input.inputFingerprint(),c)))).toList());
    }
    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=30)
    public ActionService.Created approve(long owner,Approval input){
        if(input==null || input.candidateIndex()==null || input.candidateIndex()<0 || input.candidateIndex()>4)throw invalid();confirmed(input.confirmed());String key=key(input.requestKey());
        var payload=new Payload("LOCAL_SUGGESTION_APPROVAL",positive(input.segmentId()),fingerprint(input.inputFingerprint()),text(input.algorithmVersion(),64,true),input.candidateIndex(),fingerprint(input.candidateFingerprint()),input.editedTitle()==null?null:text(input.editedTitle(),200,true),input.editedDescription()==null?null:text(input.editedDescription(),2000,false),date(input.dueDate()));
        String hash=sources.hash(payload);var u=owner>0?users.lockById(owner):null;if(u==null || !Boolean.TRUE.equals(u.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");
        var prior=data.byRequest(owner,key);
        if(prior!=null){
            if(!prior.requestHash().equals(hash))throw conflict("ACTION_REQUEST_REUSED");
            if(prior.deletedAt()!=null)throw fail(HttpStatus.GONE,"ACTION_DELETED","实践任务已删除，不会重新创建");
            if(!"USER_REVIEWED_LOCAL".equals(prior.origin()) || !payload.version().equals(prior.suggestionVersion()) || !Objects.equals(Math.toIntExact(payload.index()),prior.suggestionIndex()) || !payload.candidate().equals(prior.suggestionFingerprint()))throw conflict("ACTION_REQUEST_REUSED");
            return new ActionService.Created(actions.get(owner,prior.id()),true);
        }
        if(!enabled)throw disabled();if(!ActionSuggestions.VERSION.equals(payload.version()))throw conflict("ACTION_SUGGESTION_VERSION_CHANGED");
        var source=sources.preview(owner,payload.segment());if(!source.inputFingerprint().equals(payload.source()))throw conflict("ACTION_SOURCE_CHANGED");
        var batch=extract(source);if(payload.index()>=batch.items().size())throw conflict("ACTION_SUGGESTION_UNAVAILABLE");
        var selected=batch.items().get(Math.toIntExact(payload.index()));if(!selected.candidateFingerprint().equals(payload.candidate()))throw conflict("ACTION_SUGGESTION_CHANGED");
        if(selected.requiresTitleEdit() && payload.title()==null)throw fail(HttpStatus.BAD_REQUEST,"ACTION_SUGGESTION_REVIEW_REQUIRED","长操作句需要用户核对并填写任务标题");
        String title=text(payload.title()==null?selected.title():payload.title(),200,true);String description=text(payload.description()==null?selected.description():payload.description(),2000,false);
        data.insertFromSuggestion(owner,key,hash,source,title,description,payload.due(),ActionSuggestions.VERSION,selected,LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MILLIS),ZoneOffset.UTC));
        var row=Objects.requireNonNull(data.byRequest(owner,key));return new ActionService.Created(actions.get(owner,row.id()),false);
    }
    private com.fragpicker.common.api.ApiException disabled(){return fail(HttpStatus.CONFLICT,"ACTION_SUGGESTIONS_DISABLED","本地行动候选已停用，仍可手动创建任务");}
}

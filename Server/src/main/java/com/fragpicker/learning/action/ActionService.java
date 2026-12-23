package com.fragpicker.learning.action;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.user.UserAccountMapper;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.learning.action.ActionRules.*;

@Service
@Profile("database")
public class ActionService {
    public record Item(long id,long fragmentId,long segmentId,long sourceRevision,String title,String description,LocalDate dueDate,
        String status,String resultNote,String origin,long revision,Instant completedAt,boolean overdue,Instant createdAt,Instant updatedAt,
        String suggestionVersion,Integer suggestionIndex,String suggestionFingerprint){
        @Override public String toString(){return "ActionItem[id="+id+"]";}
    }
    public record Detail(Item action,String basisStatus,ActionSourceService.Preview source,String interpretation){
        @Override public String toString(){return "ActionDetail[id="+action.id()+"]";}
    }
    public record Created(Detail detail,boolean reused){}
    public record Changed(Detail detail,boolean reused,boolean applied,long receiptRevision){}
    public record Page<T>(List<T> items,Long nextBefore){public Page{items=List.copyOf(items);}}
    public record Event(long id,long actionId,String kind,String provenance,long actionRevision,long sourceRevision,
        String sourceFingerprint,Instant occurredAt,Instant receivedAt,LocalDate businessDate,String businessZone){}
    public record Progress(long openActions,long completedActions,long overdueActions,long recordedCompletions,long recordedReopens,
        LocalDate businessDate,String businessZone,String interpretation){}
    private record Creation(long segment,String source,String title,String description,LocalDate due){}
    private record Editing(String title,String description,LocalDate due,String result){}
    private record Completion(boolean completed,String result){}
    private record Command(String kind,long action,long revision,Object payload){}
    private final ActionMapper data;private final ActionSourceService sources;private final UserAccountMapper users;private final Clock clock;
    public ActionService(ActionMapper data,ActionSourceService sources,UserAccountMapper users,Clock clock){this.data=data;this.sources=sources;this.users=users;this.clock=clock;}
    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=30)
    public Created create(long owner,ActionCommands.Create input){
        if(input==null)throw invalid();confirmed(input.confirmed());String key=key(input.requestKey());long segment=positive(input.segmentId());
        var normalized=new Creation(segment,fingerprint(input.sourceFingerprint()),text(input.title(),200,true),text(input.description(),2000,false),date(input.dueDate()));
        String hash=sources.hash(normalized);lockOwner(owner);var prior=data.byRequest(owner,key);
        if(prior!=null){if(!prior.requestHash().equals(hash))throw conflict("ACTION_REQUEST_REUSED");if(prior.deletedAt()!=null)throw gone();return new Created(detail(owner,prior),true);}
        var source=sources.preview(owner,segment);if(!source.inputFingerprint().equals(normalized.source()))throw conflict("ACTION_SOURCE_CHANGED");
        data.insertAction(owner,key,hash,source,normalized.title(),normalized.description(),normalized.due(),now());
        return new Created(detail(owner,Objects.requireNonNull(data.byRequest(owner,key))),false);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=20)
    public Detail get(long owner,long id){sources.enabled(owner);return detail(owner,existing(owner,id,false));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=15)
    public Page<Item> page(long owner,String state,Long fragment,Long segment,Long topic,Boolean overdue,Long before,int limit){
        sources.enabled(owner);status(state);if(fragment!=null)positive(fragment);if(segment!=null)positive(segment);if(topic!=null)positive(topic);paging(before,limit);
        var day=today();var rows=data.pageActions(owner,state,fragment,segment,topic,overdue,day,before,limit+1);var items=rows.stream().limit(limit).map(r->item(r,day)).toList();
        return new Page<>(items,rows.size()>limit?items.getLast().id():null);
    }
    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=30)
    public Changed edit(long owner,long id,ActionCommands.Edit input){
        if(input==null || input.description()==null || input.resultNote()==null)throw invalid();confirmed(input.confirmed());String key=key(input.eventId());long revision=positive(input.revision());
        var payload=new Editing(text(input.title(),200,true),text(input.description(),2000,false),date(input.dueDate()),text(input.resultNote(),4000,false));
        String hash=sources.hash(new Command("EDIT",id,revision,payload));lockOwner(owner);var row=existing(owner,id,true);var replay=replay(owner,row,key,"EDIT",hash,revision);if(replay!=null)return replay;
        version(row,revision);if(row.status().equals("COMPLETED") && !meaningful(payload.result()))throw invalid();
        boolean applied=!row.title().equals(payload.title()) || !row.description().equals(payload.description()) || !Objects.equals(row.dueDate(),payload.due()) || !row.resultNote().equals(payload.result());
        if(applied)data.updateText(owner,id,payload.title(),payload.description(),payload.due(),payload.result(),now());
        return acknowledge(owner,row,key,"EDIT",hash,revision,applied);
    }
    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=30)
    public Changed complete(long owner,long id,ActionCommands.Completion input){
        if(input==null || input.completed()==null || input.resultNote()==null)throw invalid();confirmed(input.confirmed());String key=key(input.eventId());long revision=positive(input.revision());
        String note=text(input.resultNote(),4000,false);if(input.completed() && !meaningful(note))throw invalid();var payload=new Completion(input.completed(),note);
        String hash=sources.hash(new Command("STATUS",id,revision,payload));lockOwner(owner);var row=existing(owner,id,true);var replay=replay(owner,row,key,"STATUS",hash,revision);if(replay!=null)return replay;
        version(row,revision);if(!detail(owner,row).basisStatus().equals("CURRENT"))throw conflict("ACTION_SOURCE_CHANGED");
        String target=input.completed()?"COMPLETED":"OPEN";boolean transition=!row.status().equals(target),applied=transition || !row.resultNote().equals(note);
        var at=now();if(applied)data.updateState(owner,id,target,note,input.completed()?(transition?at:row.completedAt()):null,at);
        long result=applied?Math.addExact(revision,1):revision;data.insertReceipt(owner,key,id,"STATUS",hash,revision,result,applied,at);
        if(transition)data.insertLearningEvent(owner,row,key,input.completed()?"PRACTICE_COMPLETED":"PRACTICE_REOPENED",result,at,at.toInstant(ZoneOffset.UTC).atZone(ZONE).toLocalDate());
        return new Changed(detail(owner,existing(owner,id,false)),false,applied,result);
    }
    @Transactional(isolation=Isolation.REPEATABLE_READ,timeout=30)
    public Changed bindSource(long owner,long id,ActionCommands.SourceBinding input){
        if(input==null)throw invalid();confirmed(input.confirmed());String key=key(input.eventId());long revision=positive(input.revision());String source=fingerprint(input.sourceFingerprint());
        String hash=sources.hash(new Command("SOURCE",id,revision,source));lockOwner(owner);var row=existing(owner,id,true);var replay=replay(owner,row,key,"SOURCE",hash,revision);if(replay!=null)return replay;
        version(row,revision);var current=sources.preview(owner,row.segmentId());if(!current.inputFingerprint().equals(source))throw conflict("ACTION_SOURCE_CHANGED");
        boolean applied=!Objects.equals(row.sourceFingerprint(),source);if(applied)data.updateSource(owner,id,current,now());
        return acknowledge(owner,row,key,"SOURCE",hash,revision,applied);
    }
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void delete(long owner,long id,Long expectedRevision){
        long revision=positive(expectedRevision);positive(id);lockOwner(owner);var row=data.lockAction(owner,id);if(row==null)throw missing();
        if(row.deletedAt()!=null){if(row.revision()!=revision && row.revision()-1!=revision)throw conflict("ACTION_CHANGED");return;}
        version(row,revision);data.clearLearningEvents(owner,id);data.clearModelOrigin(owner,id);data.tombstone(owner,id,now());
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=15)
    public Page<Event> events(long owner,LocalDate from,LocalDate to,Long before,int limit){
        sources.enabled(owner);date(from);date(to);if(from!=null && to!=null && from.isAfter(to))throw invalid();paging(before,limit);
        var rows=data.pageEvents(owner,from,to,before,limit+1);var items=rows.stream().limit(limit).map(r->new Event(r.id(),r.actionId(),r.eventKind(),r.provenance(),r.actionRevision(),r.sourceRevision(),r.sourceFingerprint(),instant(r.occurredAt()),instant(r.receivedAt()),r.businessDate(),r.businessZone())).toList();
        return new Page<>(items,rows.size()>limit?items.getLast().id():null);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ,timeout=15)
    public Progress progress(long owner){sources.enabled(owner);var day=today();var c=data.counts(owner,day);return new Progress(c.openActions(),c.completedActions(),c.overdueActions(),c.recordedCompletions(),c.recordedReopens(),day,"Asia/Shanghai","USER_REPORTED_ACTIONS_NOT_WATCH_TIME_OR_MASTERY;CURRENT_STATE_SEPARATE_FROM_TRANSITION_HISTORY");}
    private Changed acknowledge(long owner,ActionMapper.Row row,String key,String kind,String hash,long revision,boolean applied){long result=applied?Math.addExact(revision,1):revision;data.insertReceipt(owner,key,row.id(),kind,hash,revision,result,applied,now());return new Changed(detail(owner,existing(owner,row.id(),false)),false,applied,result);}
    private Changed replay(long owner,ActionMapper.Row row,String key,String kind,String hash,long revision){var r=data.receiptByKey(owner,key);if(r==null)return null;if(r.actionId()!=row.id() || !r.commandKind().equals(kind) || !r.requestHash().equals(hash) || r.expectedRevision()!=revision)throw conflict("ACTION_EVENT_REUSED");return new Changed(detail(owner,row),true,r.applied(),r.resultRevision());}
    private Detail detail(long owner,ActionMapper.Row row){
        ActionSourceService.Preview source=null;try{var current=sources.preview(owner,row.segmentId());if(current.inputFingerprint().equals(row.sourceFingerprint()))source=current;}catch(ApiException unavailable){if(unavailable.status()==HttpStatus.UNAUTHORIZED)throw unavailable;}
        return new Detail(item(row),source==null?"STALE":"CURRENT",source,"USER_DEFINED_TASK;COMPLETION_AND_RESULTS_SELF_REPORTED;SOURCE_SEMANTIC_SUPPORT_NOT_ASSESSED;ORIGIN_REFERS_TO_CREATION_ONLY");
    }
    private Item item(ActionMapper.Row r){return item(r,today());}
    private Item item(ActionMapper.Row r,LocalDate observedDay){return new Item(r.id(),r.fragmentId(),r.segmentId(),r.sourceRevision(),r.title(),r.description(),r.dueDate(),r.status(),r.resultNote(),r.origin(),r.revision(),instant(r.completedAt()),r.status().equals("OPEN") && r.dueDate()!=null && r.dueDate().isBefore(observedDay),instant(r.createdAt()),instant(r.updatedAt()),r.suggestionVersion(),r.suggestionIndex(),r.suggestionFingerprint());}
    private ActionMapper.Row existing(long owner,long id,boolean lock){positive(id);var r=lock?data.lockAction(owner,id):data.getAction(owner,id);if(r==null)throw missing();if(r.deletedAt()!=null)throw gone();return r;}
    private void lockOwner(long owner){var u=owner>0?users.lockById(owner):null;if(u==null || !Boolean.TRUE.equals(u.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");}
    private void version(ActionMapper.Row row,long revision){if(row.revision()!=revision)throw conflict("ACTION_CHANGED");}
    private void paging(Long before,int limit){if(before!=null)positive(before);if(limit<1 || limit>50)throw invalid();}
    private LocalDate today(){return LocalDate.now(clock.withZone(ZONE));}
    private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MILLIS),ZoneOffset.UTC);}
    private Instant instant(LocalDateTime value){return value==null?null:value.toInstant(ZoneOffset.UTC);}
    private ApiException missing(){return fail(HttpStatus.NOT_FOUND,"ACTION_UNAVAILABLE","实践任务不可用");}
    private ApiException gone(){return fail(HttpStatus.GONE,"ACTION_DELETED","实践任务已删除，不会重新创建");}
}

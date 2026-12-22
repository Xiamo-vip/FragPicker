package com.fragpicker.review;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.user.UserAccountMapper;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
public class ReviewScheduleService {
    public record Submit(String eventId,@JsonDeserialize(using=ReviewCardService.ExactLong.class) Long cardRevision,String rating,Instant reviewedAt){}
    public record Memory(String state,Integer step,Double stability,Double difficulty,Instant dueAt,Instant lastReviewAt,
                         int reviewCount,int lapseCount,long revision,String algorithmVersion,String interpretation){}
    public record Event(long id,String eventId,long cardId,long cardRevision,String rating,Instant reviewedAt,Instant receivedAt,int sequenceNo,Memory after){}
    public record Accepted(Event event,Memory current,boolean reused){}
    public record History(List<Event> items,Long nextBefore){}
    public record Due(ReviewCardService.Card card,Memory memory){}
    public record DuePage(List<Due> items,Instant asOf,Instant nextAfterDue,Long nextAfterId){}
    private final ReviewScheduleMapper data;
    private final ReviewCardMapper cardData;
    private final ReviewCardService cards;
    private final UserAccountMapper users;
    private final FsrsEngine engine;
    private final Clock clock;
    public ReviewScheduleService(ReviewScheduleMapper data,ReviewCardMapper cardData,ReviewCardService cards,UserAccountMapper users,FsrsEngine engine,Clock clock){
        this.data=data;this.cardData=cardData;this.cards=cards;this.users=users;this.engine=engine;this.clock=clock;
    }
    @Transactional
    public Accepted submit(long owner,long card,Submit input){
        if(input==null || input.cardRevision()==null || input.cardRevision()<1 || input.cardRevision()==Long.MAX_VALUE
            || !Set.of("AGAIN","HARD","GOOD","EASY").contains(input.rating()==null?"":input.rating()))throw invalid();
        String eventId=eventId(input.eventId());
        var account=owner>0?users.lockById(owner):null;
        if(account==null || !Boolean.TRUE.equals(account.getEnabled()))throw new ApiException(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");
        var source=card(owner,card);
        LocalDateTime client=input.reviewedAt()==null?null:utc(input.reviewedAt());
        var prior=data.event(owner,eventId);
        if(prior!=null){
            if(prior.cardId()!=card || prior.cardRevision()!=input.cardRevision() || !prior.rating().equals(input.rating()) || !Objects.equals(client,prior.clientReviewedAt()))throw conflict();
            return new Accepted(event(prior),memory(owner,source),true);
        }
        if(input.cardRevision()!=source.revision())throw new ApiException(HttpStatus.CONFLICT,"REVIEW_CARD_CHANGED","卡片已修改，请刷新后再评分");
        Instant now=clock.instant().truncatedTo(ChronoUnit.MILLIS),at=client==null?now:instant(client);
        if(at.isBefore(instant(source.updatedAt())) || at.isAfter(now.plusSeconds(300)))throw invalid();
        var oldState=data.state(owner,card);if(oldState!=null && oldState.cardRevision()!=source.revision())oldState=null;
        if(oldState!=null)version(oldState.algorithmVersion(),oldState.schedulerJson());
        var latest=data.latest(owner,card,source.revision());
        if(latest!=null)version(latest.algorithmVersion(),latest.schedulerJson());
        if((oldState==null)!=(latest==null) || (latest!=null && latest.sequenceNo()!=oldState.reviewCount()))throw new IllegalStateException("Inconsistent review history");
        if(oldState!=null && oldState.reviewCount()>=10000)throw new ApiException(HttpStatus.TOO_MANY_REQUESTS,"REVIEW_HISTORY_LIMIT","此版本卡片复习记录已达处理上限");
        boolean append=latest==null || utc(at).isAfter(latest.reviewedAt()) || (utc(at).equals(latest.reviewedAt()) && eventId.compareTo(latest.eventId())>0);
        var events=new ArrayList<ReviewScheduleMapper.StoredEvent>();
        if(!append){events.addAll(data.replay(owner,card,source.revision()));if(events.size()!=oldState.reviewCount())throw new IllegalStateException("Incomplete review history");}
        for(var old:events)version(old.algorithmVersion(),old.schedulerJson());
        events.add(new ReviewScheduleMapper.StoredEvent(0,eventId,card,input.cardRevision(),input.rating(),utc(at),client,utc(now),FsrsEngine.VERSION,engine.configuration(),"{}",0,0));
        events.sort(Comparator.comparing(ReviewScheduleMapper.StoredEvent::reviewedAt).thenComparing(ReviewScheduleMapper.StoredEvent::eventId));
        var value=append && oldState!=null?engine.decode(oldState.cardJson()):engine.initial(instant(source.updatedAt()));
        int sequence=append && oldState!=null?oldState.reviewCount():0,lapses=append && oldState!=null?oldState.lapseCount():0;
        for(var e:events){
            if(value.state().equals("REVIEW") && e.rating().equals("AGAIN"))lapses++;
            value=engine.review(value,e.rating(),instant(e.reviewedAt()));sequence++;
            if(e.id()==0)data.insert(owner,new ReviewScheduleMapper.StoredEvent(0,e.eventId(),card,e.cardRevision(),e.rating(),e.reviewedAt(),e.clientReviewedAt(),e.receivedAt(),e.algorithmVersion(),e.schedulerJson(),value.cardJson(),sequence,lapses));
            else if(data.result(owner,e.id(),value.cardJson(),sequence,lapses)!=1)throw new IllegalStateException("Missing review event");
        }
        data.save(owner,card,source.revision(),FsrsEngine.VERSION,engine.configuration(),value,utc(value.dueAt()),utc(value.lastReviewAt()),sequence,lapses,oldState==null?1:Math.addExact(oldState.revision(),1),utc(now));
        return new Accepted(event(data.event(owner,eventId)),memory(owner,source),false);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Memory get(long owner,long id){return memory(owner,card(owner,id));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public History history(long owner,long id,Long before,int limit){
        card(owner,id);if((before!=null && before<1) || limit<1 || limit>50)throw invalid();
        var rows=data.history(owner,id,before,limit+1);boolean more=rows.size()>limit;
        return new History(rows.stream().limit(limit).map(this::event).toList(),more?rows.get(limit-1).id():null);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public DuePage due(long owner,int limit,Instant asOf,Instant afterDue,Long afterId){
        Instant now=clock.instant().truncatedTo(ChronoUnit.MILLIS),cutoff=asOf==null?now:asOf.truncatedTo(ChronoUnit.MILLIS);
        if(limit<1 || limit>50 || cutoff.isAfter(now) || cutoff.isBefore(now.minus(7,ChronoUnit.DAYS))
            || (afterDue==null)!=(afterId==null) || (afterId!=null && afterId<1) || (afterDue!=null && afterDue.isAfter(cutoff)))throw invalid();
        var rows=data.due(owner,utc(cutoff),afterDue==null?null:utc(afterDue),afterId,limit+1);boolean more=rows.size()>limit;
        var values=rows.stream().limit(limit).map(key->{var c=card(owner,key.id());return new Due(cards.card(c),memory(owner,c));}).toList();
        return new DuePage(values,cutoff,more?instant(rows.get(limit-1).dueAt()):null,more?rows.get(limit-1).id():null);
    }
    private ReviewCardMapper.Row card(long owner,long id){
        if(id<1)throw invalid();var c=cardData.get(owner,id);
        if(c==null || c.deleted())throw new ApiException(HttpStatus.NOT_FOUND,"REVIEW_CARD_UNAVAILABLE","卡片或来源片段不可用");return c;
    }
    private Memory memory(long owner,ReviewCardMapper.Row c){
        var s=data.state(owner,c.id());
        if(s==null || s.cardRevision()!=c.revision())return new Memory("NEW",0,null,null,instant(c.updatedAt()),null,0,0,0,FsrsEngine.VERSION,"MODEL_ESTIMATE_NOT_MASTERY");
        version(s.algorithmVersion(),s.schedulerJson());return memory(engine.decode(s.cardJson()),s.reviewCount(),s.lapseCount(),s.revision(),s.algorithmVersion());
    }
    private Memory memory(FsrsEngine.Value v,int count,int lapses,long revision,String version){return new Memory(v.state(),v.step(),v.stability(),v.difficulty(),v.dueAt(),v.lastReviewAt(),count,lapses,revision,version,"MODEL_ESTIMATE_NOT_MASTERY");}
    private Event event(ReviewScheduleMapper.StoredEvent e){
        version(e.algorithmVersion(),e.schedulerJson());
        return new Event(e.id(),e.eventId(),e.cardId(),e.cardRevision(),e.rating(),instant(e.reviewedAt()),instant(e.receivedAt()),e.sequenceNo(),memory(engine.decode(e.cardJson()),e.sequenceNo(),e.lapseCount(),e.sequenceNo(),e.algorithmVersion()));
    }
    private void version(String version,String configuration){if(!engine.supports(version,configuration))throw new ApiException(HttpStatus.CONFLICT,"REVIEW_SCHEDULER_VERSION","复习算法版本不匹配，需要显式升级");}
    private static String eventId(String value){if(value==null || !value.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))throw invalid();return UUID.fromString(value).toString();}
    private static LocalDateTime utc(Instant value){try{return LocalDateTime.ofInstant(value.truncatedTo(ChronoUnit.MILLIS),ZoneOffset.UTC);}catch(DateTimeException e){throw invalid();}}
    private static Instant instant(LocalDateTime value){return value.toInstant(ZoneOffset.UTC);}
    private static ApiException invalid(){return new ApiException(HttpStatus.BAD_REQUEST,"INVALID_REVIEW_EVENT","请检查评分、卡片版本、事件标识和复习时间");}
    private static ApiException conflict(){return new ApiException(HttpStatus.CONFLICT,"REVIEW_EVENT_CHANGED","此事件标识已用于其他评分，请核对记录");}
}

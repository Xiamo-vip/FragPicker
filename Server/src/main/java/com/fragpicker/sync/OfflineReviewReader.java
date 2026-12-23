package com.fragpicker.sync;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.review.*;
import com.fragpicker.user.UserAccountMapper;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.sync.OfflineReviewProtocol.*;

/** A bounded, owner-scoped consistent pull; no events, cards or memory states are created by reads. */
@Service @Profile("database")
public class OfflineReviewReader {
    public record Receipt(String eventId,long serverEventId,long cardId,long cardRevision,String rating,Instant reviewedAt,Instant clientReviewedAt,Instant receivedAt,String algorithmVersion,int sequenceNo){}
    public record ReceiptItem(String eventId,String status,Receipt receipt){}
    public record ReceiptPage(String version,Instant asOf,List<ReceiptItem> items){}
    public record CardState(long cardId,String availability,Long cardRevision,String evidenceStatus,ReviewScheduleService.Memory memory,String stateErrorCode){}
    public record Snapshot(String version,Instant asOf,List<CardState> cards){}
    private final ReviewCardService cards;private final ReviewCardMapper cardData;private final FsrsEngine engine;private final ReviewScheduleMapper events;private final UserAccountMapper users;private final Clock clock;private final SyncIdentityService identity;
    public OfflineReviewReader(ReviewCardService cards,ReviewCardMapper cardData,FsrsEngine engine,ReviewScheduleMapper events,UserAccountMapper users,Clock clock,SyncIdentityService identity){this.cards=cards;this.cardData=cardData;this.engine=engine;this.events=events;this.users=users;this.clock=clock;this.identity=identity;}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Snapshot state(long owner,Cards input){return state(owner,input,null); }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Snapshot state(long owner,Cards input,String expectedInstance){
        if(input==null)throw invalid();active(owner);identity.requireExpected(expectedInstance);Instant asOf=now();var result=new ArrayList<CardState>();
        for(long id:input.cardIds()){
            // Classify expected absence/version conflicts without catching exceptions from joined transactional beans:
            // an inner runtime exception would otherwise mark this entire read snapshot rollback-only.
            var row=cardData.get(owner,id);
            if(row==null || row.deleted()){result.add(new CardState(id,"UNAVAILABLE",null,null,null,null));continue;}
            var detail=cards.get(owner,id);var stored=events.state(owner,id);ReviewScheduleService.Memory memory=null;String error=null;
            if(stored==null || stored.cardRevision()!=row.revision())memory=new ReviewScheduleService.Memory("NEW",0,null,null,utc(row.updatedAt()),null,0,0,0,FsrsEngine.VERSION,"MODEL_ESTIMATE_NOT_MASTERY");
            else if(!engine.supports(stored.algorithmVersion(),stored.schedulerJson()))error="REVIEW_SCHEDULER_VERSION";
            else {var v=engine.decode(stored.cardJson());memory=new ReviewScheduleService.Memory(v.state(),v.step(),v.stability(),v.difficulty(),v.dueAt(),v.lastReviewAt(),stored.reviewCount(),stored.lapseCount(),stored.revision(),stored.algorithmVersion(),"MODEL_ESTIMATE_NOT_MASTERY");}
            result.add(new CardState(id,"AVAILABLE",row.revision(),detail.evidenceStatus(),memory,error));
        }
        return new Snapshot(VERSION,asOf,List.copyOf(result));
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public ReceiptPage receipts(long owner,Receipts input){return receipts(owner,input,null); }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public ReceiptPage receipts(long owner,Receipts input,String expectedInstance){
        if(input==null)throw invalid();active(owner);identity.requireExpected(expectedInstance);Instant asOf=now();var rows=new ArrayList<ReceiptItem>();
        for(String id:input.eventIds()){var e=events.event(owner,id);rows.add(new ReceiptItem(id,e==null?"UNKNOWN":"APPLIED",e==null?null:receipt(e)));}
        return new ReceiptPage(VERSION,asOf,List.copyOf(rows));
    }
    public void active(long owner){var u=owner>0?users.selectById(owner):null;if(u==null || !Boolean.TRUE.equals(u.getEnabled()))throw new ApiException(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");}
    private Instant now(){return clock.instant().truncatedTo(ChronoUnit.MILLIS);}
    static Receipt receipt(ReviewScheduleMapper.StoredEvent e){return new Receipt(e.eventId(),e.id(),e.cardId(),e.cardRevision(),e.rating(),utc(e.reviewedAt()),utc(e.clientReviewedAt()),utc(e.receivedAt()),e.algorithmVersion(),e.sequenceNo());}
    private static Instant utc(LocalDateTime t){return t==null?null:t.toInstant(ZoneOffset.UTC);}
}

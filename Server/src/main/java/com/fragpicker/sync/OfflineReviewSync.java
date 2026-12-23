package com.fragpicker.sync;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.review.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import static com.fragpicker.sync.OfflineReviewProtocol.*;

/** Deliberately not one batch transaction: each proxied scheduling call commits before its item is acknowledged. */
@Service @Profile("database")
public class OfflineReviewSync {
    public record Result(String eventId,long cardId,String status,boolean acknowledged,boolean retryable,String errorCode,OfflineReviewReader.Receipt receipt){}
    public record Response(String version,List<Result> results,OfflineReviewReader.Snapshot snapshot){}
    private final OfflineReviewWriter writer;private final SyncIdentityService identity;private final ReviewScheduleMapper events;private final OfflineReviewReader reader;
    public OfflineReviewSync(OfflineReviewWriter writer,ReviewScheduleMapper events,OfflineReviewReader reader,SyncIdentityService identity){this.writer=writer;this.events=events;this.reader=reader;this.identity=identity;}
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public Response upload(long owner,Batch batch){return upload(owner,batch,null); }
    @Transactional(propagation=Propagation.NOT_SUPPORTED)
    public Response upload(long owner,Batch batch,String expectedInstance){
        if(batch==null)throw invalid();reader.active(owner);identity.requireExpected(expectedInstance);var results=new ArrayList<Result>();
        for(var entry:batch.events()){
            if(!FsrsEngine.VERSION.equals(entry.algorithmVersion())){results.add(failed(entry,"CONFLICT","REVIEW_SCHEDULER_VERSION"));continue;}
            try{
                var accepted=writer.submit(owner,entry,expectedInstance);
                var stored=events.event(owner,entry.eventId());
                // Concurrent deletion between the committed write and receipt lookup yields no false acknowledgment.
                if(stored==null)results.add(failed(entry,"UNAVAILABLE","REVIEW_CARD_UNAVAILABLE"));
                else if(stored.cardId()!=entry.cardId() || stored.cardRevision()!=entry.cardRevision() || !stored.rating().equals(entry.rating()) || !entry.reviewedAt().equals(stored.clientReviewedAt()==null?null:stored.clientReviewedAt().toInstant(java.time.ZoneOffset.UTC)) || !stored.algorithmVersion().equals(entry.algorithmVersion()))results.add(failed(entry,"CONFLICT","REVIEW_EVENT_CHANGED"));
                else results.add(new Result(entry.eventId(),entry.cardId(),accepted.reused()?"REUSED":"APPLIED",true,false,null,OfflineReviewReader.receipt(stored)));
            }catch(ApiException e){
                if(e.status()==HttpStatus.UNAUTHORIZED || e.status()==HttpStatus.FORBIDDEN || e.code().equals("SYNC_INSTANCE_CHANGED") || e.code().equals("SYNC_INSTANCE_INVALID"))throw e;
                switch(e.code()){
                    case "REVIEW_CARD_UNAVAILABLE"->results.add(failed(entry,"UNAVAILABLE",e.code()));
                    case "REVIEW_CARD_CHANGED","REVIEW_EVENT_CHANGED","REVIEW_SCHEDULER_VERSION","REVIEW_HISTORY_LIMIT"->results.add(failed(entry,"CONFLICT",e.code()));
                    case "INVALID_REVIEW_EVENT"->results.add(failed(entry,"INVALID",e.code()));
                    default->results.add(failed(entry,"RETRYABLE","SYNC_RETRY"));
                }
            }catch(RuntimeException e){results.add(failed(entry,"RETRYABLE","SYNC_RETRY"));}
        }
        var ids=batch.events().stream().map(Entry::cardId).distinct().sorted().toList();
        return new Response(VERSION,List.copyOf(results),reader.state(owner,new Cards(VERSION,ids),expectedInstance));
    }
    private static Result failed(Entry e,String status,String code){return new Result(e.eventId(),e.cardId(),status,false,status.equals("RETRYABLE"),code,null);}
}

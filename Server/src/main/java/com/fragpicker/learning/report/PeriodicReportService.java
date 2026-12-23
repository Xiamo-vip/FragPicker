package com.fragpicker.learning.report;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.review.ReviewCardService.ExactLong;
import com.fragpicker.review.ReviewGenerationJobController.ExactBoolean;
import com.fragpicker.user.UserAccountMapper;
import java.time.*;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
public class PeriodicReportService {
    public record Build(String requestKey,String period,LocalDate date,@JsonDeserialize(using=ExactLong.class)Long expectedRevision,@JsonDeserialize(using=ExactBoolean.class)Boolean confirmed){}
    public record Cancel(String requestKey,@JsonDeserialize(using=ExactLong.class)Long expectedRevision,@JsonDeserialize(using=ExactBoolean.class)Boolean confirmed){}
    public record Meta(long id,String period,LocalDate startDate,LocalDate endExclusive,String creationOrigin,String version,String state,
        long revision,int attempts,Instant dueAt,Instant observedAt,Instant builtAt,String errorCode,Instant createdAt,Instant updatedAt){}
    public record Mutation(Meta report,boolean reused,long receiptRevision){}
    public record Lookup(String period,LocalDate startDate,LocalDate endExclusive,long expectedRevision,Meta report){}
    public record Detail(Meta report,String evidenceStatus,Instant verifiedAt,GrowthFactsService.Facts facts,String interpretation){}
    public record Page(List<Meta> items,Long nextBefore){public Page{items=List.copyOf(items);}}
    private final PeriodicReportMapper data;private final PeriodicReportQueue queue;private final GrowthFactsService facts;
    private final UserAccountMapper users;private final ReportSnapshot codec;private final Clock clock;
    public PeriodicReportService(PeriodicReportMapper data,PeriodicReportQueue queue,GrowthFactsService facts,UserAccountMapper users,ReportSnapshot codec,Clock clock){this.data=data;this.queue=queue;this.facts=facts;this.users=users;this.codec=codec;this.clock=clock;}
    public Mutation build(long owner,Build b){if(b==null || !Boolean.TRUE.equals(b.confirmed()) || b.expectedRevision()==null)throw PeriodicReportQueue.invalid();return mutation(queue.build(owner,b.requestKey(),b.period(),b.date(),b.expectedRevision()));}
    public Mutation cancel(long owner,long id,Cancel c){if(c==null || !Boolean.TRUE.equals(c.confirmed()) || c.expectedRevision()==null)throw PeriodicReportQueue.invalid();return mutation(queue.cancel(owner,id,c.requestKey(),c.expectedRevision()));}
    private Mutation mutation(PeriodicReportQueue.Mutation m){return new Mutation(meta(m.row()),m.reused(),m.receiptRevision());}
    private void owner(long owner){var u=owner>0?users.selectById(owner):null;if(u==null || !Boolean.TRUE.equals(u.getEnabled()))throw PeriodicReportQueue.error(org.springframework.http.HttpStatus.UNAUTHORIZED,"SESSION_INVALID");}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Lookup lookup(long owner,String kind,LocalDate date){owner(owner);var p=ReportPeriod.resolve(kind,date,clock.instant());var row=data.window(owner,p.kind(),p.startDate());return new Lookup(p.kind(),p.startDate(),p.endExclusive(),row==null?0:row.revision(),row==null?null:meta(row));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Detail get(long owner,long id){
        owner(owner);if(id<1)throw PeriodicReportQueue.invalid();var row=data.get(owner,id);if(row==null)throw PeriodicReportQueue.missing();
        String interpretation="FACTS_ONLY_NO_MODEL;CLIENT_REVIEW_TIME_AND_SELF_REPORTED_PRACTICE_NOT_WATCH_TIME_OR_MASTERY;VERIFIED_AGAINST_CURRENT_RETAINED_RECORDS";
        if(!row.state().equals("SUCCEEDED"))return new Detail(meta(row),"NOT_READY",null,null,interpretation);
        try{queue.window(row);}catch(RuntimeException e){return new Detail(meta(row),"INVALID_WINDOW",null,null,interpretation);}
        if(!ReportSnapshot.VERSION.equals(row.formatVersion()) || row.snapshotRevision()==null || row.snapshotRevision()!=row.revision() || row.builtAt()==null || row.observedAt()==null)return new Detail(meta(row),"INVALID_SNAPSHOT",null,null,interpretation);
        var live=facts.get(owner,row.periodKind(),ReportSnapshot.anchor(row.startDate()));var capture=codec.capture(live);
        String evidence=codec.status(row.snapshotJson(),row.fingerprint(),capture);
        return new Detail(meta(row),evidence,live.observedAt(),evidence.equals("CURRENT")?live:null,interpretation);
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page page(long owner,String kind,Long before,int limit){owner(owner);if(kind!=null && !Set.of("WEEK","MONTH","YEAR").contains(kind) || before!=null && before<1 || limit<1 || limit>50)throw PeriodicReportQueue.invalid();var rows=data.page(owner,kind,before,limit+1);boolean more=rows.size()>limit;return new Page(rows.stream().limit(limit).map(PeriodicReportService::meta).toList(),more?rows.get(limit-1).id():null);}
    static Meta meta(PeriodicReportMapper.Row r){return new Meta(r.id(),r.periodKind(),r.startDate(),r.endDate(),r.creationOrigin(),r.formatVersion(),r.state(),r.revision(),r.attempts(),instant(r.dueAt()),instant(r.observedAt()),instant(r.builtAt()),r.errorCode(),instant(r.createdAt()),instant(r.updatedAt()));}
    private static Instant instant(LocalDateTime t){return t==null?null:t.toInstant(ZoneOffset.UTC);}
}

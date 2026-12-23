package com.fragpicker.learning.report;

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
@Transactional(isolation=Isolation.REPEATABLE_READ)
public class PeriodicReportQueue {
    public record Lease(long owner,long id,long revision,String token,String kind,LocalDate start,LocalDate end){@Override public String toString(){return "ReportLease[id="+id+"]";}}
    public record Mutation(PeriodicReportMapper.Row row,boolean reused,long receiptRevision){}
    private final PeriodicReportMapper data;private final UserAccountMapper users;private final ReportSnapshot codec;private final PeriodicReportSettings settings;private final Clock clock;
    public PeriodicReportQueue(PeriodicReportMapper data,UserAccountMapper users,ReportSnapshot codec,PeriodicReportSettings settings,Clock clock){this.data=data;this.users=users;this.codec=codec;this.settings=settings;this.clock=clock;}
    LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant().truncatedTo(ChronoUnit.MILLIS),ZoneOffset.UTC);}
    private void owner(long owner){var u=owner>0?users.lockById(owner):null;if(u==null || !Boolean.TRUE.equals(u.getEnabled()))throw error(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");}
    public Mutation build(long owner,String key,String kind,LocalDate date,long expected){
        key=key(key);revision(expected,true);if(date==null)throw invalid();var p=ReportPeriod.resolve(kind,date,clock.instant());
        var hash=ReportSnapshot.hash(codec.encode(List.of("BUILD",p.kind(),p.startDate(),p.endExclusive(),expected)));owner(owner);
        var prior=data.receipt(owner,key);if(prior!=null)return replay(owner,prior,"BUILD",hash);
        var row=data.window(owner,p.kind(),p.startDate());
        if((row==null || !Set.of("PENDING","RUNNING").contains(row.state())) && data.active(owner)>=12)throw error(HttpStatus.TOO_MANY_REQUESTS,"REPORT_QUEUE_FULL");
        if(row==null){if(expected!=0)throw changed();data.insert(owner,p,"USER",now());row=data.window(owner,p.kind(),p.startDate());}
        else{row=data.lock(owner,row.id());if(row.revision()!=expected)throw changed();if(!row.endDate().equals(p.endExclusive()))data.repairWindow(owner,row.id(),p.endExclusive());data.enqueue(owner,row.id(),now());row=data.get(owner,row.id());}
        data.insertReceipt(owner,key,"BUILD",hash,row.id(),row.revision(),now());return new Mutation(row,false,row.revision());
    }
    public Mutation cancel(long owner,long id,String key,long expected){
        key=key(key);revision(expected,false);if(id<1)throw invalid();var hash=ReportSnapshot.hash(codec.encode(List.of("CANCEL",id,expected)));owner(owner);
        var prior=data.receipt(owner,key);if(prior!=null)return replay(owner,prior,"CANCEL",hash);
        var row=data.lock(owner,id);if(row==null)throw missing();if(row.revision()!=expected || !Set.of("PENDING","RUNNING").contains(row.state()))throw changed();
        data.stop(owner,id,"CANCELLED",null,now());row=data.get(owner,id);data.insertReceipt(owner,key,"CANCEL",hash,id,row.revision(),now());return new Mutation(row,false,row.revision());
    }
    private Mutation replay(long owner,PeriodicReportMapper.Receipt prior,String kind,String hash){if(!prior.commandKind().equals(kind) || !prior.requestHash().equals(hash))throw error(HttpStatus.CONFLICT,"REPORT_REQUEST_REUSED");var row=data.get(owner,prior.reportId());if(row==null)throw missing();return new Mutation(row,true,prior.resultRevision());}
    public Optional<Lease> claim(){
        var ref=data.nextDue(now());if(ref==null)return Optional.empty();owner(ref.userId());var r=data.lock(ref.userId(),ref.id());var now=now();if(r==null)return Optional.empty();
        boolean due=r.state().equals("PENDING") && !r.dueAt().isAfter(now),expired=r.state().equals("RUNNING") && r.leaseExpiresAt()!=null && !r.leaseExpiresAt().isAfter(now);
        if(!due && !expired)return Optional.empty();
        if(r.attempts()>=3){data.stop(r.userId(),r.id(),"FAILED","REPORT_LEASE_EXHAUSTED",now);return Optional.empty();}
        try{window(r);}catch(RuntimeException e){data.stop(r.userId(),r.id(),"FAILED","REPORT_WINDOW_INVALID",now);return Optional.empty();}
        if(!ReportSnapshot.VERSION.equals(r.formatVersion())){data.stop(r.userId(),r.id(),"FAILED","REPORT_VERSION_UNAVAILABLE",now);return Optional.empty();}
        String token=UUID.randomUUID().toString();data.claim(r.userId(),r.id(),token,now.plus(settings.leaseDuration()),now);r=data.get(r.userId(),r.id());
        return Optional.of(new Lease(r.userId(),r.id(),r.revision(),token,r.periodKind(),r.startDate(),r.endDate()));
    }
    public boolean complete(Lease lease,ReportSnapshot.Capture result){
        var row=leased(lease);if(row==null)return false;var now=now();
        if(result==null || result.observedAt().isAfter(now.toInstant(ZoneOffset.UTC))){data.stop(lease.owner(),lease.id(),"FAILED","REPORT_CLOCK_CHANGED",now);return false;}
        return data.complete(lease.owner(),lease.id(),lease.revision(),lease.token(),result.text(),result.fingerprint(),LocalDateTime.ofInstant(result.observedAt(),ZoneOffset.UTC),now.plus(settings.checkDelay()),now)==1;
    }
    public void failed(Lease lease){if(leased(lease)!=null)data.stop(lease.owner(),lease.id(),"FAILED","REPORT_BUILD_FAILED",now());}
    private PeriodicReportMapper.Row leased(Lease lease){if(lease==null)return null;owner(lease.owner());var row=data.lock(lease.owner(),lease.id());return row!=null && row.state().equals("RUNNING") && row.revision()==lease.revision() && Objects.equals(row.leaseToken(),lease.token()) && row.leaseExpiresAt()!=null && row.leaseExpiresAt().isAfter(now())?row:null;}
    public PeriodicReportMapper.Row reserveCheck(){
        var ref=data.nextCheck(now());if(ref==null)return null;owner(ref.userId());var row=data.lock(ref.userId(),ref.id());
        if(row==null || !row.state().equals("SUCCEEDED") || row.nextCheckAt().isAfter(now()))return null;data.checked(row.userId(),row.id(),now().plus(settings.checkDelay()));return row;
    }
    public boolean refreshIfChanged(PeriodicReportMapper.Row ref,ReportSnapshot.Capture live){
        owner(ref.userId());var row=data.lock(ref.userId(),ref.id());if(row==null || row.revision()!=ref.revision() || !row.state().equals("SUCCEEDED"))return false;
        if(!codec.status(row.snapshotJson(),row.fingerprint(),live).equals("CURRENT")){if(data.active(row.userId())>=12)return false;data.enqueue(row.userId(),row.id(),now());return true;}return false;
    }
    @Transactional(propagation=Propagation.SUPPORTS,noRollbackFor=RuntimeException.class)
    public ReportPeriod window(PeriodicReportMapper.Row row){var p=ReportPeriod.resolve(row.periodKind(),ReportSnapshot.anchor(row.startDate()),clock.instant());if(!row.startDate().equals(p.startDate()) || !row.endDate().equals(p.endExclusive()))throw invalid();return p;}
    static void revision(long n,boolean zero){if(n<(zero?0:1) || n>Long.MAX_VALUE-10)throw invalid();}
    static String key(String raw){try{String k=UUID.fromString(raw).toString();if(!k.equals(raw))throw invalid();return k;}catch(RuntimeException e){throw invalid();}}
    static ApiException invalid(){return error(HttpStatus.BAD_REQUEST,"INVALID_PERIODIC_REPORT");}
    static ApiException missing(){return error(HttpStatus.NOT_FOUND,"REPORT_UNAVAILABLE");}
    static ApiException changed(){return error(HttpStatus.CONFLICT,"REPORT_CHANGED");}
    static ApiException error(HttpStatus status,String code){return new ApiException(status,code,"请核对报告周期、任务版本与确认内容");}
}

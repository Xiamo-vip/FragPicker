package com.fragpicker.usage;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.integration.chat.ChatModelProperties;
import com.fragpicker.user.UserAccountMapper;
import java.math.BigDecimal;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
@Transactional(propagation=Propagation.REQUIRES_NEW,isolation=Isolation.READ_COMMITTED,timeout=10)
public class UsageLedgerService {
    public static final List<String> COVERED=List.of("ENRICHMENT","DIGEST","CHAT","CLAIM_COMPARE","REVIEW_GENERATE","FEYNMAN_FEEDBACK","ACTION_GENERATE");
    private final com.fragpicker.knowledge.claim.compare.ComparisonJobMapper comparisons;
    private com.fragpicker.review.ReviewGenerationMapper reviews;
    private org.springframework.beans.factory.ObjectProvider<com.fragpicker.review.ReviewDraftPreviewService> reviewPreviews;
    @org.springframework.beans.factory.annotation.Autowired
    public void reviewSupport(com.fragpicker.review.ReviewGenerationMapper reviews,org.springframework.beans.factory.ObjectProvider<com.fragpicker.review.ReviewDraftPreviewService> previews){this.reviews=reviews;this.reviewPreviews=previews;}
    private com.fragpicker.review.FeynmanGenerationMapper feynmans;
    private org.springframework.beans.factory.ObjectProvider<com.fragpicker.review.FeynmanGenerationQueue> feynmanInputs;
    @org.springframework.beans.factory.annotation.Autowired
    public void feynmanSupport(com.fragpicker.review.FeynmanGenerationMapper jobs,org.springframework.beans.factory.ObjectProvider<com.fragpicker.review.FeynmanGenerationQueue> inputs){this.feynmans=jobs;this.feynmanInputs=inputs;}
    private com.fragpicker.learning.action.ActionAiMapper actionJobs;
    private org.springframework.beans.factory.ObjectProvider<com.fragpicker.learning.action.ActionAiQueue> actionInputs;
    private org.springframework.beans.factory.ObjectProvider<com.fragpicker.learning.action.ActionAiSettings> actionSettings;
    @org.springframework.beans.factory.annotation.Autowired
    public void actionSupport(com.fragpicker.learning.action.ActionAiMapper jobs,org.springframework.beans.factory.ObjectProvider<com.fragpicker.learning.action.ActionAiQueue> inputs,org.springframework.beans.factory.ObjectProvider<com.fragpicker.learning.action.ActionAiSettings> settings){this.actionJobs=jobs;this.actionInputs=inputs;this.actionSettings=settings;}
    private com.fragpicker.learning.report.ReportChatMapper reportChats;
    private org.springframework.beans.factory.ObjectProvider<com.fragpicker.learning.report.PeriodicReportToolReader> reportReader;
    @org.springframework.beans.factory.annotation.Autowired
    public void reportChatSupport(com.fragpicker.learning.report.ReportChatMapper mapper,org.springframework.beans.factory.ObjectProvider<com.fragpicker.learning.report.PeriodicReportToolReader> reader){this.reportChats=mapper;this.reportReader=reader;}
    public record Change(Long expectedRevision,boolean enabled,Integer dailyCallLimit,BigDecimal dailyCostLimit,String pricingFingerprint,boolean acknowledgeOverrun) {}
    public record Policy(boolean enabled,int dailyCallLimit,BigDecimal dailyCostLimit,String currency,String pricingFingerprint,boolean blocked,long revision) {}
    public record BudgetView(Policy policy,UsageProperties.Quote currentQuote,LocalDate businessDate,UsageMapper.Totals today,List<String> coveredPurposes) {}
    public record Summary(LocalDate fromDate,LocalDate toDate,List<String> coveredPurposes,boolean newRequestsOnly,List<UsageMapper.Day> days) {}
    public record Page(List<UsageMapper.Entry> items,Long nextAfter) {}
    private final UsageMapper data;
    private final UserAccountMapper users;
    private final UsageProperties properties;
    private final ChatModelProperties chat;
    private final Clock clock;
    public UsageLedgerService(UsageMapper data,UserAccountMapper users,UsageProperties properties,ChatModelProperties chat,Clock clock){
        this(data,users,properties,chat,clock,null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public UsageLedgerService(UsageMapper data,UserAccountMapper users,UsageProperties properties,ChatModelProperties chat,Clock clock,com.fragpicker.knowledge.claim.compare.ComparisonJobMapper comparisons){
        this.comparisons=comparisons;
        this.data=data;this.users=users;this.properties=properties;this.chat=chat;this.clock=clock;properties.validate();
    }
    private LocalDateTime now(){return LocalDateTime.ofInstant(clock.instant(),ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS);}
    public static LocalDate dayOf(Instant time){return time.atZone(ZoneId.of("Asia/Shanghai")).toLocalDate();}
    public static LocalDateTime nextDay(Instant time){return LocalDateTime.ofInstant(dayOf(time).plusDays(1).atStartOfDay(ZoneId.of("Asia/Shanghai")).toInstant(),ZoneOffset.UTC);}
    private static ApiException fail(HttpStatus status,String code){return new ApiException(status,code,"请刷新用量与预算，核对模型计价和限额");}
    private void owner(long owner){var user=owner>0?users.lockById(owner):null;
        if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw fail(HttpStatus.UNAUTHORIZED,"SESSION_INVALID");}
    private UsageMapper.Budget ensure(long owner,UsageProperties.Quote quote){var b=data.budget(owner);
        if(b==null){data.insertBudget(owner,quote.currency(),quote.fingerprint(),now());b=data.budget(owner);}return b;}
    private Policy policy(UsageMapper.Budget b,UsageProperties.Quote q){return b==null?new Policy(false,0,null,q.currency(),q.fingerprint(),false,0):
        new Policy(b.enabled(),b.dailyCallLimit(),b.dailyCostLimit(),b.currency(),b.pricingFingerprint(),b.blocked(),b.revision());}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public BudgetView budget(long owner){var q=properties.quote(chat);var day=dayOf(clock.instant());return new BudgetView(policy(data.budget(owner),q),q,day,data.totals(owner,day),COVERED);}
    public BudgetView update(long owner,Change input){
        if(input==null || input.expectedRevision()==null || input.expectedRevision()<0 || input.dailyCallLimit()==null
            || input.dailyCallLimit()<0 || input.dailyCallLimit()>1000000 || input.dailyCostLimit()!=null && (input.dailyCostLimit().signum()<0
            || input.dailyCostLimit().scale()>8 || input.dailyCostLimit().compareTo(new BigDecimal("1000000000"))>0))throw fail(HttpStatus.BAD_REQUEST,"INVALID_MODEL_BUDGET");
        owner(owner);var q=properties.quote(chat);var b=ensure(owner,q);
        if(b.revision()!=input.expectedRevision())throw fail(HttpStatus.CONFLICT,"MODEL_BUDGET_CHANGED");
        if(input.enabled() && !q.fingerprint().equals(input.pricingFingerprint()))throw fail(HttpStatus.CONFLICT,"MODEL_PRICING_CHANGED");
        if(input.enabled() && b.blocked() && !input.acknowledgeOverrun())throw fail(HttpStatus.CONFLICT,"MODEL_BUDGET_ACK_REQUIRED");
        if(input.enabled() && input.dailyCostLimit()!=null){
            if(!q.priced())throw fail(HttpStatus.BAD_REQUEST,"MODEL_USAGE_PRICE_REQUIRED");
            var totals=data.totals(owner,dayOf(clock.instant()));
            if(totals.unpriced()>0)throw fail(HttpStatus.CONFLICT,"MODEL_USAGE_UNPRICED_HISTORY");
            if(totals.currencies()>0 && (totals.currencies()!=1 || !q.currency().equals(totals.currency())))throw fail(HttpStatus.CONFLICT,"MODEL_USAGE_CURRENCY_CHANGED");
        }
        if(data.updateBudget(owner,input.enabled(),input.dailyCallLimit(),input.dailyCostLimit(),q.currency(),q.fingerprint(),now())!=1)throw new IllegalStateException("Budget update lost");
        data.wake(owner,now());data.wakeDigests(owner,now());if(comparisons!=null)comparisons.wake(owner,now());if(reviews!=null)reviews.wake(owner,now());if(feynmans!=null)feynmans.wake(owner,now());if(actionJobs!=null)actionJobs.wake(owner,now());return budget(owner);
    }
    public UsageMapper.Entry admit(long owner,long video,String key,long inputBytes){
        return admit(owner,video,key,inputBytes,null);
    }
    public UsageMapper.Entry admit(long owner,long video,String key,long inputBytes,com.fragpicker.knowledge.EnrichmentLease lease){
        return admitManaged(owner,video,key,inputBytes,lease,null,null,null,null);
    }
    public UsageMapper.Entry admitDigest(com.fragpicker.digest.DigestLease lease,String hash,String key,long inputBytes){
        if(lease==null || hash==null || !hash.matches("[a-f0-9]{64}"))throw new IllegalArgumentException("Invalid digest usage scope");
        return admitManaged(lease.userId(),null,key,inputBytes,null,lease,hash,null,null);
    }
    public UsageMapper.Entry admitChat(com.fragpicker.chat.persistence.StoredChatTurn turn,int round,String key,long inputBytes){
        if(turn==null || round<0 || round>3)throw new IllegalArgumentException("Invalid streaming turn scope");
        return admitManaged(turn.userId(),null,key,inputBytes,null,null,null,turn,round);
    }
    private UsageMapper.Entry admitManaged(long owner,Long video,String key,long inputBytes,com.fragpicker.knowledge.EnrichmentLease lease,
            com.fragpicker.digest.DigestLease digest,String hash,com.fragpicker.chat.persistence.StoredChatTurn turn,Integer round){
        return admitManaged(owner,video,key,inputBytes,lease,digest,hash,turn,round,null,null);
    }
    public UsageMapper.Entry admitComparison(com.fragpicker.knowledge.claim.compare.CompareLease lease,String pricing,long inputBytes){
        if(lease==null || pricing==null || comparisons==null)throw new IllegalArgumentException("Missing comparison admission scope");
        return admitManaged(lease.userId(),null,UUID.randomUUID().toString(),inputBytes,null,null,null,null,null,lease,pricing);
    }
    private UsageMapper.Entry admitManaged(long owner,Long video,String key,long inputBytes,com.fragpicker.knowledge.EnrichmentLease lease,
            com.fragpicker.digest.DigestLease digest,String hash,com.fragpicker.chat.persistence.StoredChatTurn turn,Integer round,com.fragpicker.knowledge.claim.compare.CompareLease comparison,String pricing){
        return admitManaged(owner,video,key,inputBytes,lease,digest,hash,turn,round,comparison,pricing,null);
    }
    public UsageMapper.Entry admitReview(com.fragpicker.review.ReviewGenerationQueue.Lease lease,String pricing,long inputBytes){
        if(lease==null || reviews==null || reviewPreviews==null || pricing==null)throw new IllegalArgumentException("Missing review admission scope");
        return admitManaged(lease.owner(),null,UUID.randomUUID().toString(),inputBytes,null,null,null,null,null,null,pricing,lease);
    }
    private UsageMapper.Entry admitManaged(long owner,Long video,String key,long inputBytes,com.fragpicker.knowledge.EnrichmentLease lease,
        com.fragpicker.digest.DigestLease digest,String hash,com.fragpicker.chat.persistence.StoredChatTurn turn,Integer round,
        com.fragpicker.knowledge.claim.compare.CompareLease comparison,String pricing,com.fragpicker.review.ReviewGenerationQueue.Lease review){
        return admitManaged(owner,video,key,inputBytes,lease,digest,hash,turn,round,comparison,pricing,review,null);
    }
    public UsageMapper.Entry admitFeynman(com.fragpicker.review.FeynmanGenerationQueue.Lease lease,String pricing,long inputBytes){
        if(lease==null || feynmans==null || feynmanInputs==null || pricing==null)throw new IllegalArgumentException("Missing Feynman admission scope");
        return admitManaged(lease.owner(),null,UUID.randomUUID().toString(),inputBytes,null,null,null,null,null,null,pricing,null,lease);
    }
    public UsageMapper.Entry admitActionAi(com.fragpicker.learning.action.ActionAiQueue.Lease lease,String pricing,long inputBytes){
        if(lease==null || actionJobs==null || actionInputs==null || actionSettings==null || pricing==null)throw new IllegalArgumentException("Missing action admission scope");
        return admitManaged(lease.owner(),null,UUID.randomUUID().toString(),inputBytes,null,null,null,null,null,null,pricing,null,null,lease);
    }
    private UsageMapper.Entry admitManaged(long owner,Long video,String key,long inputBytes,com.fragpicker.knowledge.EnrichmentLease lease,
        com.fragpicker.digest.DigestLease digest,String hash,com.fragpicker.chat.persistence.StoredChatTurn turn,Integer round,
        com.fragpicker.knowledge.claim.compare.CompareLease comparison,String pricing,com.fragpicker.review.ReviewGenerationQueue.Lease review,
        com.fragpicker.review.FeynmanGenerationQueue.Lease feynman){
        return admitManaged(owner,video,key,inputBytes,lease,digest,hash,turn,round,comparison,pricing,review,feynman,null);
    }
    private UsageMapper.Entry admitManaged(long owner,Long video,String key,long inputBytes,com.fragpicker.knowledge.EnrichmentLease lease,
        com.fragpicker.digest.DigestLease digest,String hash,com.fragpicker.chat.persistence.StoredChatTurn turn,Integer round,
        com.fragpicker.knowledge.claim.compare.CompareLease comparison,String pricing,com.fragpicker.review.ReviewGenerationQueue.Lease review,
        com.fragpicker.review.FeynmanGenerationQueue.Lease feynman,com.fragpicker.learning.action.ActionAiQueue.Lease action){
        owner(owner);var q=properties.quote(chat);var b=ensure(owner,q);var instant=clock.instant();
        Long reviewVideo=null;
        if(action!=null){
            var row=actionJobs.lock(owner,action.id());
            if(row==null || !row.state().equals("RUNNING") || !row.callState().equals("NOT_STARTED") || !Objects.equals(row.leaseToken(),action.token()) || row.leaseExpiresAt()==null || !row.leaseExpiresAt().isAfter(actionJobs.now()))throw new UsageAdmissionFailure("AI_BUDGET_LEASE_CHANGED",now().plusHours(1));
            if(!actionSettings.getObject().enabled() || !q.providerEnabled())throw new UsageAdmissionFailure("AI_ACTION_PROVIDER_DISABLED",now().plusHours(1));
            if(!q.fingerprint().equals(pricing) || !row.pricingHash().equals(pricing))throw new UsageAdmissionFailure("AI_BUDGET_PRICING_CHANGED",now().plusHours(1));
            try{actionInputs.getObject().confirmedInput(row);}catch(ApiException e){throw new UsageAdmissionFailure("AI_ACTION_SOURCE_CHANGED",now().plusHours(1));}
            reviewVideo=row.fragmentId();
        }
        if(feynman!=null){
            var row=feynmans.lock(owner,feynman.id());
            if(row==null || !row.state().equals("RUNNING") || !row.callState().equals("NOT_STARTED") || !Objects.equals(row.leaseToken(),feynman.token()) || row.leaseExpiresAt()==null || !row.leaseExpiresAt().isAfter(feynmans.now()))throw new UsageAdmissionFailure("AI_BUDGET_LEASE_CHANGED",now().plusHours(1));
            if(!q.providerEnabled())throw new UsageAdmissionFailure("AI_FEYNMAN_PROVIDER_DISABLED",now().plusHours(1));
            if(!q.fingerprint().equals(pricing) || !row.pricingHash().equals(pricing))throw new UsageAdmissionFailure("AI_BUDGET_PRICING_CHANGED",now().plusHours(1));
            try{feynmanInputs.getObject().confirmedInput(row);}catch(ApiException e){throw new UsageAdmissionFailure("AI_FEYNMAN_SOURCE_CHANGED",now().plusHours(1));}
            reviewVideo=row.fragmentId();
        }
        if(review!=null){
            var row=reviews.lock(owner,review.id());
            if(row==null || !row.state().equals("RUNNING") || !row.callState().equals("NOT_STARTED") || !Objects.equals(row.leaseToken(),review.token()) || row.leaseExpiresAt()==null || !row.leaseExpiresAt().isAfter(now()))throw new UsageAdmissionFailure("AI_BUDGET_LEASE_CHANGED",now().plusHours(1));
            if(!q.providerEnabled())throw new UsageAdmissionFailure("AI_REVIEW_PROVIDER_DISABLED",now().plusHours(1));
            if(!q.fingerprint().equals(pricing) || !row.pricingHash().equals(pricing))throw new UsageAdmissionFailure("AI_BUDGET_PRICING_CHANGED",now().plusHours(1));
            var current=reviewPreviews.getObject().preview(owner,row.segmentId());
            if(!current.inputFingerprint().equals(row.inputHash()) || !row.algorithmVersion().equals(com.fragpicker.review.ReviewDrafts.VERSION))throw new UsageAdmissionFailure("AI_REVIEW_SOURCE_CHANGED",now().plusHours(1));
            reviewVideo=row.fragmentId();
        }
        if(key==null || !key.matches("[0-9a-fA-F-]{36}") || inputBytes<0)throw new IllegalArgumentException("Invalid usage admission");
        UUID.fromString(key);
        if(comparison!=null){
            if(comparisons.validAdmission(comparison)==null)throw new UsageAdmissionFailure("AI_BUDGET_LEASE_CHANGED",now().plusHours(1));
            if(!q.fingerprint().equals(pricing) || !pricing.equals(comparisons.pricing(comparison)))throw new UsageAdmissionFailure("AI_BUDGET_PRICING_CHANGED",now().plusHours(1));
        }
        if(lease!=null && (lease.userId()!=owner || lease.fragmentId()!=video || data.validLease(lease)==null))
            throw new UsageAdmissionFailure("AI_BUDGET_LEASE_CHANGED",now().plusHours(1));
        if(video!=null && data.source(owner,video)==null)throw new UsageAdmissionFailure("AI_BUDGET_SOURCE_UNAVAILABLE",now().plusHours(1));
        if(digest!=null && data.validDigest(digest)==null)throw new UsageAdmissionFailure("AI_BUDGET_LEASE_CHANGED",now().plusHours(1));
        if(turn!=null){
            if(data.validChat(turn)==null)throw new UsageAdmissionFailure("AI_BUDGET_CHAT_CHANGED",now().plusHours(1));
            if(data.chatRounds(owner,turn.id())!=round)throw new UsageAdmissionFailure("AI_BUDGET_CHAT_ALREADY_STARTED",now().plusHours(1));
            if(reportChats!=null || turn.reportInterpretation()){
                if(reportChats==null || reportReader==null)throw new UsageAdmissionFailure("AI_REPORT_CONTEXT_CHANGED",now().plusHours(1));
                var required=reportChats.required(owner,turn.id());var bound=reportChats.get(owner,turn.id());
                if(required==null || required!=turn.reportInterpretation() || required!=(bound!=null))throw new UsageAdmissionFailure("AI_REPORT_CONTEXT_CHANGED",now().plusHours(1));
                if(bound!=null){
                    if(round!=0)throw new UsageAdmissionFailure("AI_BUDGET_CHAT_ALREADY_STARTED",now().plusHours(1));
                    if(!q.providerEnabled())throw new UsageAdmissionFailure("AI_REPORT_PROVIDER_DISABLED",now().plusHours(1));
                    if(!q.fingerprint().equals(bound.pricingFingerprint()))throw new UsageAdmissionFailure("AI_BUDGET_PRICING_CHANGED",now().plusHours(1));
                    try{var current=reportReader.getObject().read(owner,bound.periodKind(),bound.anchorDate().toString());
                        if(!com.fragpicker.learning.report.ReportChatService.matches(bound,current) || !bound.intentHash().equals(com.fragpicker.learning.report.ReportChatService.intentHash(turn.question(),new com.fragpicker.learning.report.ReportChatService.Input(bound.reportId(),bound.reportRevision(),bound.inputFingerprint(),bound.pricingFingerprint(),true))))throw new IllegalStateException();
                    }catch(RuntimeException changed){throw new UsageAdmissionFailure("AI_REPORT_SOURCE_CHANGED",now().plusHours(1));}
                }
            }
        }
        if(b.enabled()){
            if(b.blocked())throw new UsageAdmissionFailure("AI_BUDGET_OVERRUN_REVIEW",now().plusHours(1));
            if(!q.fingerprint().equals(b.pricingFingerprint()))throw new UsageAdmissionFailure("AI_BUDGET_PRICING_CHANGED",now().plusHours(1));
            // This byte check is a local input guard, not a tokenizer or invoice assertion.
            if(b.dailyCostLimit()!=null && inputBytes>q.inputTokenCeiling()-1024L)throw new UsageAdmissionFailure("AI_BUDGET_INPUT_BOUND",now().plusHours(1));
            var totals=data.totals(owner,dayOf(instant));
            if(totals.admitted()>=b.dailyCallLimit())throw new UsageAdmissionFailure("AI_BUDGET_CALL_LIMIT",nextDay(instant));
            if(b.dailyCostLimit()!=null){
                if(!q.priced() || totals.unpriced()>0)throw new UsageAdmissionFailure("AI_BUDGET_UNPRICED_USAGE",nextDay(instant));
                if(totals.currencies()>0 && (totals.currencies()!=1 || !q.currency().equals(totals.currency())))throw new UsageAdmissionFailure("AI_BUDGET_CURRENCY_CHANGED",nextDay(instant));
                if(totals.committed().add(q.perRequestReserve()).compareTo(b.dailyCostLimit())>0)throw new UsageAdmissionFailure("AI_BUDGET_COST_LIMIT",nextDay(instant));
            }
        }
        data.start(owner,action!=null || feynman!=null || review!=null?reviewVideo:video,digest==null?null:digest.id(),turn==null?null:turn.id(),round,action!=null?"ACTION_GENERATE":feynman!=null?"FEYNMAN_FEEDBACK":review!=null?"REVIEW_GENERATE":comparison!=null?"CLAIM_COMPARE":turn!=null?"CHAT":digest==null?"ENRICHMENT":"DIGEST",key,q,dayOf(instant),inputBytes,now());
        long id=data.inserted();
        // Reservation and unconfirmed-call fence commit together before external I/O.
        if(digest!=null && data.beginDigest(digest,hash)!=1)throw new IllegalStateException("Digest admission fence lost");
        if(comparison!=null && comparisons.admitted(comparison,id,q.model())!=1)throw new IllegalStateException("Comparison admission fence lost");
        if(review!=null && reviews.admitted(review,id,q.model())!=1)throw new IllegalStateException("Review admission fence lost");
        if(feynman!=null && feynmans.admitted(feynman,id,q.model())!=1)throw new IllegalStateException("Feynman admission fence lost");
        if(action!=null && actionJobs.admitted(action,id,q.model())!=1)throw new IllegalStateException("Action admission fence lost");
        return data.get(owner,id);
    }
    public void finishActionAi(long owner,long id,Long input,Long output,long elapsed,String reason){finishEntry(owner,id,input,output,elapsed,reason,"ACTION_GENERATE");}
    public void finishReview(long owner,long id,Long input,Long output,long elapsed,String reason){finishEntry(owner,id,input,output,elapsed,reason,"REVIEW_GENERATE");}
    public void finishFeynman(long owner,long id,Long input,Long output,long elapsed,String reason){finishEntry(owner,id,input,output,elapsed,reason,"FEYNMAN_FEEDBACK");}
    public void finish(long owner,long id,Long input,Long output,long elapsed,String reason){
        finishEntry(owner,id,input,output,elapsed,reason,null);
    }
    public void finishStream(long owner,long id,Long input,Long output,long elapsed,String reason){
        finishEntry(owner,id,input,output,elapsed,reason,"CHAT");
    }
    public void finishComparison(long owner,long id,Long input,Long output,long elapsed,String reason){finishEntry(owner,id,input,output,elapsed,reason,"CLAIM_COMPARE");}
    private void finishEntry(long owner,long id,Long input,Long output,long elapsed,String reason,String latePurpose){
        if(elapsed<0)throw new IllegalArgumentException("Invalid usage elapsed time");
        // Deletion wins: late responses must not recreate user/source usage.
        if(users.lockById(owner)==null)return;var entry=data.get(owner,id);
        boolean complete=input!=null && output!=null && input>=0 && output>=0;
        if(entry==null || latePurpose!=null && !entry.purpose().equals(latePurpose)
            || !(entry.state().equals("STARTED") || latePurpose!=null && complete && entry.state().equals("UNKNOWN")))return;
        String state=!complete?"UNKNOWN":input>entry.inputCap() || output>entry.outputCap()?"OVERRUN":"REPORTED";
        BigDecimal cost=complete && entry.inputRate()!=null?UsageProperties.cost(input,output,entry.inputRate(),entry.outputRate()):null;
        if(!complete){input=null;output=null;}
        String why=state.equals("OVERRUN")?"TOKEN_BOUND_EXCEEDED":entry.state().equals("UNKNOWN")?(entry.purpose().equals("ACTION_GENERATE")?"LATE_ACTION_USAGE":entry.purpose().equals("FEYNMAN_FEEDBACK")?"LATE_FEYNMAN_USAGE":entry.purpose().equals("REVIEW_GENERATE")?"LATE_REVIEW_USAGE":entry.purpose().equals("CLAIM_COMPARE")?"LATE_COMPARISON_USAGE":"LATE_STREAM_USAGE"):reason;
        if(why!=null && !why.matches("[A-Z_]{1,64}"))throw new IllegalArgumentException("Invalid usage reason");
        if(data.finish(owner,id,entry.state(),state,input,output,cost,elapsed,why,now())!=1)throw new IllegalStateException("Usage completion lost");
        if(state.equals("OVERRUN"))data.block(owner,now());
    }
    private LocalDate[] range(LocalDate from,LocalDate to){
        if(to==null)to=dayOf(clock.instant());if(from==null)from=to.minusDays(6);
        if(from.getYear()<1970 || to.getYear()>9999 || from.isAfter(to) || ChronoUnit.DAYS.between(from,to)>365)throw fail(HttpStatus.BAD_REQUEST,"INVALID_USAGE_RANGE");
        return new LocalDate[]{from,to};
    }
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Summary summary(long owner,LocalDate from,LocalDate to){var r=range(from,to);return new Summary(r[0],r[1],COVERED,true,data.days(owner,r[0],r[1]));}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Page list(long owner,LocalDate from,LocalDate to,long after,int limit){
        if(after<0 || limit<1 || limit>50)throw fail(HttpStatus.BAD_REQUEST,"INVALID_USAGE_PAGE");var r=range(from,to);
        var rows=data.list(owner,r[0],r[1],after,limit+1);boolean more=rows.size()>limit;var result=List.copyOf(rows.subList(0,Math.min(rows.size(),limit)));
        return new Page(result,more?result.getLast().id():null);
    }
    @Transactional(readOnly=true)
    public UsageMapper.Entry get(long owner,long id){var result=id>0?data.get(owner,id):null;if(result==null)throw fail(HttpStatus.NOT_FOUND,"MODEL_USAGE_NOT_FOUND");return result;}
}

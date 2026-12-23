package com.fragpicker.learning.report;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.user.UserAccountMapper;
import java.math.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

@Service
@Profile("database")
public class GrowthFactsService {
    public static final String VERSION="GROWTH_FACTS_V1";
    public record Ratio(long numerator,long denominator,BigDecimal percent,String interpretation){}
    public record Ratings(long again,long hard,long good,long easy){}
    public record Counts(long collectedVideos,long savedSegments,long submissionRequests,long duplicateResourceRequests,
        long reviewEvents,long reviewedCards,long reviewedVideos,Ratings ratings,long practiceCompletions,
        long practiceReopens,long practicedActions,long activeLearningDays,int longestLearningStreakDays){}
    public record Day(LocalDate date,long collections,long savedSegments,long reviewEvents,long practiceCompletions,long practiceReopens,boolean learningActivity){}
    public record TopVideo(long fragmentId,long reviewEvents,long reviewedCards,Instant lastReviewedAt){}
    public record Unavailable(String metric,String reason){}
    public record Facts(String version,String period,LocalDate startDate,LocalDate endExclusive,String businessZone,
        Instant observedAt,boolean provisional,String scope,Counts counts,Ratio collectedReviewCohort,
        Ratio duplicateResourceSubmissions,List<Day> days,List<TopVideo> mostReviewedVideos,List<Unavailable> unavailable){
        public Facts{days=List.copyOf(days);mostReviewedVideos=List.copyOf(mostReviewedVideos);unavailable=List.copyOf(unavailable);}
    }
    private final GrowthFactsMapper data;private final UserAccountMapper users;private final Clock clock;
    public GrowthFactsService(GrowthFactsMapper data,UserAccountMapper users,Clock clock){this.data=data;this.users=users;this.clock=clock;}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Facts get(long owner,String period,LocalDate date){
        var user=owner>0?users.selectById(owner):null;
        if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw new ApiException(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");
        var p=ReportPeriod.resolve(period,date,clock.instant().truncatedTo(ChronoUnit.MILLIS));
        long collected=data.collections(owner,p),segments=data.segments(owner,p);var submissions=data.submissions(owner,p);
        var reviews=data.reviews(owner,p);var practice=data.practice(owner,p);var days=calendar(p,civilDays(data.buckets(owner,p)));
        long cohort=data.reviewedCohort(owner,p);var top=data.top(owner,p).stream().map(t->new TopVideo(t.fragmentId(),t.events(),t.cards(),t.lastReviewedAt().toInstant(ZoneOffset.UTC))).toList();
        var counts=new Counts(collected,segments,submissions.requests(),submissions.duplicates(),reviews.events(),reviews.cards(),reviews.videos(),
            new Ratings(reviews.again(),reviews.hard(),reviews.good(),reviews.easy()),practice.completions(),practice.reopens(),practice.actions(),days.stream().filter(Day::learningActivity).count(),longestStreak(days));
        return new Facts(VERSION,p.kind(),p.startDate(),p.endExclusive(),ReportPeriod.ZONE.getId(),p.asOf(),p.provisional(),
            "RETAINED_RECORDS_AT_READ_TIME_NOT_LIFETIME_TOTALS",counts,
            ratio(cohort,collected,"PERIOD_COLLECTIONS_WITH_FSRS_REVIEW_IN_SAME_PERIOD_NOT_VIEWS"),
            ratio(submissions.duplicates(),submissions.requests(),"DUPLICATE_RESOURCE_SUBMISSIONS_NOT_SEMANTIC_KNOWLEDGE_DUPLICATION"),days,top,
            List.of(new Unavailable("VIDEO_OPENS","PLAYER_ACTIVITY_NOT_YET_RECORDED"),new Unavailable("WATCH_DURATION_MS","NO_VERIFIED_PLAYBACK_INTERVAL_LEDGER"),
                new Unavailable("MOST_WATCHED_VIDEOS","REVIEW_EVENTS_ARE_NOT_WATCH_EVENTS"),new Unavailable("REVIEW_COMPLETION_RATE","HISTORICAL_DUE_TASK_DENOMINATOR_NOT_RECORDED"),
                new Unavailable("KNOWLEDGE_MASTERY","REVIEWS_AND_SELF_REPORTED_PRACTICE_DO_NOT_ESTABLISH_MASTERY"),
                new Unavailable("HISTORICAL_INTEREST_DISTRIBUTION","NO_VERSIONED_DOMAIN_SNAPSHOT")));
    }
    static Ratio ratio(long n,long d,String meaning){if(n<0 || d<0 || n>d)throw new IllegalStateException("Invalid report counts");return new Ratio(n,d,d==0?null:BigDecimal.valueOf(n).multiply(BigDecimal.valueOf(100)).divide(BigDecimal.valueOf(d),4,RoundingMode.HALF_UP),meaning);}
    // UTC-hour buckets avoid depending on MySQL timezone tables and respect historical Shanghai daylight saving.
    // The supported 1970..today zone rules have whole-hour offsets/transitions (covered by the zone-rules test).
    static List<GrowthFactsMapper.Day> civilDays(List<GrowthFactsMapper.Bucket> buckets){
        if(buckets.size()>9000)throw new IllegalStateException("Report bucket bound exceeded");
        var days=new TreeMap<LocalDate,long[]>();var seen=new HashSet<LocalDateTime>();
        for(var b:buckets){
            if(b.bucket()==null || b.bucket().getMinute()!=0 || b.bucket().getSecond()!=0 || b.bucket().getNano()!=0 || !seen.add(b.bucket()))throw new IllegalStateException("Invalid report bucket");
            var date=b.bucket().toInstant(ZoneOffset.UTC).atZone(ReportPeriod.ZONE).toLocalDate();var row=days.computeIfAbsent(date,d->new long[5]);
            long[] values={b.collections(),b.savedSegments(),b.reviewEvents(),b.practiceCompletions(),b.practiceReopens()};
            for(int i=0;i<values.length;i++){if(values[i]<0)throw new IllegalStateException("Invalid bucket counts");row[i]=Math.addExact(row[i],values[i]);}
        }
        return days.entrySet().stream().map(e->new GrowthFactsMapper.Day(e.getKey(),e.getValue()[0],e.getValue()[1],e.getValue()[2],e.getValue()[3],e.getValue()[4])).toList();
    }
    static List<Day> calendar(ReportPeriod p,List<GrowthFactsMapper.Day> rows){
        var byDate=new HashMap<LocalDate,GrowthFactsMapper.Day>();for(var r:rows){if(byDate.put(r.date(),r)!=null || r.date().isBefore(p.startDate()) || r.date().isAfter(p.observedLastDate()) || r.collections()<0 || r.savedSegments()<0 || r.reviewEvents()<0 || r.practiceCompletions()<0 || r.practiceReopens()<0)throw new IllegalStateException("Invalid daily report facts");}
        var result=new ArrayList<Day>();for(var d=p.startDate();d.isBefore(p.endExclusive()) && !d.isAfter(p.observedLastDate());d=d.plusDays(1)){
            var r=byDate.getOrDefault(d,new GrowthFactsMapper.Day(d,0,0,0,0,0));result.add(new Day(d,r.collections(),r.savedSegments(),r.reviewEvents(),r.practiceCompletions(),r.practiceReopens(),r.reviewEvents()>0 || r.practiceCompletions()>0));
        }return List.copyOf(result);
    }
    static int longestStreak(List<Day> days){int current=0,max=0;LocalDate prior=null;for(var d:days){current=d.learningActivity()?(prior!=null && prior.plusDays(1).equals(d.date())?current+1:1):0;max=Math.max(max,current);prior=d.date();}return max;}
}

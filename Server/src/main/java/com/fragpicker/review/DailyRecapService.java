package com.fragpicker.review;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.digest.*;
import com.fragpicker.user.UserAccountMapper;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Read-only current-day recall suggestions. No AI call, queue write, grading, or claimed learning duration. */
@Service
@Profile("database")
public class DailyRecapService {
    public static final String VERSION="DAILY_RECAP_V1";
    static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    public record Target(long fragmentId,Long segmentId,Long startMs,Long endMs){}
    public record Point(String text,List<Target> sources){public Point{sources=List.copyOf(sources);}}
    public record Due(ReviewCardService.Card card,Instant dueAt){}
    public record Forgotten(ReviewCardService.Card card,long againCount,long attempts,Instant lastAgainAt){}
    public record Recap(String version,LocalDate date,String businessZone,Instant asOf,int suggestedSeconds,String interpretation,
        String digestStatus,boolean digestOutdated,String highlightSelection,List<Point> highlights,long dueTotal,List<Due> due,
        long todayReviewEvents,long todayReviewedCards,DailyRecapMapper.Saved historical,String historicalSelection,
        List<DailyRecapMapper.Saved> anniversaries,List<Forgotten> frequentForgetting,LocalDate forgettingWindowStart,boolean learningGoalsAvailable){
        public Recap{highlights=List.copyOf(highlights);due=List.copyOf(due);anniversaries=List.copyOf(anniversaries);frequentForgetting=List.copyOf(frequentForgetting);}
        @Override public String toString(){return "DailyRecap[date="+date+"]";}
    }
    private final DailyRecapMapper data;private final ReviewCardMapper cardData;private final ReviewCardService cards;
    private final DigestReadService digests;private final UserAccountMapper users;private final Clock clock;
    public DailyRecapService(DailyRecapMapper data,ReviewCardMapper cardData,ReviewCardService cards,DigestReadService digests,UserAccountMapper users,Clock clock){this.data=data;this.cardData=cardData;this.cards=cards;this.digests=digests;this.users=users;this.clock=clock;}
    @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public Recap get(long owner){
        var now=clock.instant().truncatedTo(ChronoUnit.MILLIS);var date=now.atZone(ZONE).toLocalDate();
        var user=owner>0?users.selectById(owner):null;if(user==null || !Boolean.TRUE.equals(user.getEnabled()))throw new ApiException(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","请重新登录");
        var at=utc(now);var start=utc(date.atStartOfDay(ZONE).toInstant());var window=date.minusDays(29);
        String digestStatus="UNAVAILABLE",selection="TODAY_SAVED_SEGMENTS_NOT_IMPORTANCE_RANKED";boolean outdated=false;
        var points=new ArrayList<Point>();
        try{
            var digest=digests.get(owner,date.toString());digestStatus=digest.status();outdated=digest.outdated();
            if(digest.result()!=null){
                selection="EXISTING_DIGEST_ORDER";
                digest.result().points().stream().limit(3).forEach(p->points.add(new Point(p.text(),p.sourceIds().stream().map(id->new Target(id,null,null,null)).toList())));
            }
        }catch(ApiException e){if(e.status()!=HttpStatus.SERVICE_UNAVAILABLE)throw e;}
        if(points.isEmpty()){
            selection="TODAY_SAVED_SEGMENTS_NOT_IMPORTANCE_RANKED";
            for(var saved:data.today(owner,start,at))points.add(new Point(saved.text(),List.of(new Target(saved.fragmentId(),saved.segmentId(),saved.startMs(),saved.endMs()))));
        }
        var due=data.due(owner,at).stream().map(d->new Due(card(owner,d.cardId()),d.dueAt().toInstant(ZoneOffset.UTC))).toList();
        var activity=data.activity(owner,start,at);var candidates=data.historical(owner,start);
        var history=candidates.isEmpty()?null:candidates.get(new Random(date.toEpochDay()^owner).nextInt(candidates.size()));
        var forgotten=data.forgotten(owner,utc(window.atStartOfDay(ZONE).toInstant()),at).stream()
            .map(f->new Forgotten(card(owner,f.cardId()),f.againCount(),f.attempts(),f.lastAgainAt().toInstant(ZoneOffset.UTC))).toList();
        return new Recap(VERSION,date,ZONE.getId(),now,180,"GUIDANCE_NOT_TRACKED_TIME_OR_MASTERY",digestStatus,outdated,selection,points,
            data.dueCount(owner,at),due,activity.events(),activity.cards(),history,"DAILY_SEEDED_PICK_FROM_LATEST_200_OLDER_SAVED_SEGMENTS",
            data.anniversary(owner,date),forgotten,window,false);
    }
    private ReviewCardService.Card card(long owner,long id){var row=cardData.get(owner,id);if(row==null || row.deleted())throw new IllegalStateException("Recap snapshot card missing");return cards.card(row);}
    private static LocalDateTime utc(Instant instant){return LocalDateTime.ofInstant(instant,ZoneOffset.UTC);}
}

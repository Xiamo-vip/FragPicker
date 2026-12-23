package com.fragpicker.learning.report;

import java.time.*;
import java.util.List;
import org.apache.ibatis.annotations.*;

/** All timestamps are UTC; received-at cutoff includes offline work only after it actually reaches this server. */
@Mapper
public interface GrowthFactsMapper {
    record Submissions(long requests,long duplicates){}
    record Reviews(long events,long cards,long videos,long again,long hard,long good,long easy){}
    record Practice(long completions,long reopens,long actions){}
    record Day(LocalDate date,long collections,long savedSegments,long reviewEvents,long practiceCompletions,long practiceReopens){}
    record Bucket(LocalDateTime bucket,long collections,long savedSegments,long reviewEvents,long practiceCompletions,long practiceReopens){}
    record Top(long fragmentId,long events,long cards,LocalDateTime lastReviewedAt){}
    String F="f.user_id=#{owner} AND f.created_at>=#{p.utcStart} AND f.created_at<#{p.utcEnd} AND f.created_at<=#{p.utcAsOf} ";
    String R="""
        FROM review_events e JOIN review_cards c ON c.id=e.card_id AND c.user_id=e.user_id AND c.deleted=FALSE
        JOIN fragments f ON f.id=c.fragment_id AND f.user_id=c.user_id
        WHERE e.user_id=#{owner} AND e.reviewed_at>=#{p.utcStart} AND e.reviewed_at<#{p.utcEnd}
          AND e.reviewed_at<=#{p.utcAsOf} AND e.received_at<=#{p.utcAsOf}
        """;
    String A="""
        FROM learning_events e JOIN action_items a ON a.id=e.action_id AND a.user_id=e.user_id AND a.deleted_at IS NULL
        JOIN fragments f ON f.id=a.fragment_id AND f.user_id=a.user_id
        WHERE e.user_id=#{owner} AND e.occurred_at>=#{p.utcStart} AND e.occurred_at<#{p.utcEnd}
          AND e.occurred_at<=#{p.utcAsOf} AND e.received_at<=#{p.utcAsOf}
        """;
    @Select("SELECT COUNT(*) FROM fragments f WHERE "+F) @Options(timeout=5)
    long collections(@Param("owner")long owner,@Param("p")ReportPeriod period);
    @Select("SELECT COUNT(*) FROM knowledge_segments s WHERE s.user_id=#{owner} AND s.created_at>=#{p.utcStart} AND s.created_at<#{p.utcEnd} AND s.created_at<=#{p.utcAsOf}") @Options(timeout=5)
    long segments(@Param("owner")long owner,@Param("p")ReportPeriod period);
    @Select("SELECT COUNT(*) requests,COALESCE(SUM(duplicate),0) duplicates FROM submission_requests WHERE user_id=#{owner} AND created_at>=#{p.utcStart} AND created_at<#{p.utcEnd} AND created_at<=#{p.utcAsOf}") @Options(timeout=5)
    Submissions submissions(@Param("owner")long owner,@Param("p")ReportPeriod period);
    @Select("SELECT COUNT(*) events,COUNT(DISTINCT e.card_id) cards,COUNT(DISTINCT c.fragment_id) videos,COALESCE(SUM(e.rating='AGAIN'),0) again,COALESCE(SUM(e.rating='HARD'),0) hard,COALESCE(SUM(e.rating='GOOD'),0) good,COALESCE(SUM(e.rating='EASY'),0) easy "+R) @Options(timeout=5)
    Reviews reviews(@Param("owner")long owner,@Param("p")ReportPeriod period);
    @Select("SELECT COALESCE(SUM(e.event_kind='PRACTICE_COMPLETED'),0) completions,COALESCE(SUM(e.event_kind='PRACTICE_REOPENED'),0) reopens,COUNT(DISTINCT CASE WHEN e.event_kind='PRACTICE_COMPLETED' THEN e.action_id ELSE NULL END) actions "+A) @Options(timeout=5)
    Practice practice(@Param("owner")long owner,@Param("p")ReportPeriod period);
    @Select("""
        SELECT COUNT(*) FROM fragments f WHERE
        """+F+"""
        AND EXISTS(SELECT 1 FROM review_cards c JOIN review_events e ON e.card_id=c.id AND e.user_id=c.user_id
            WHERE c.user_id=#{owner} AND c.fragment_id=f.id AND c.deleted=FALSE AND e.reviewed_at>=#{p.utcStart}
              AND e.reviewed_at<#{p.utcEnd} AND e.reviewed_at<=#{p.utcAsOf} AND e.received_at<=#{p.utcAsOf})
        """) @Options(timeout=5)
    long reviewedCohort(@Param("owner")long owner,@Param("p")ReportPeriod period);
    @Select("SELECT c.fragment_id,COUNT(*) events,COUNT(DISTINCT e.card_id) cards,MAX(e.reviewed_at) last_reviewed_at "+R+" GROUP BY c.fragment_id ORDER BY events DESC,c.fragment_id LIMIT 10") @Options(timeout=5)
    List<Top> top(@Param("owner")long owner,@Param("p")ReportPeriod period);
    @Select("""
        SELECT bucket,SUM(collections) collections,SUM(saved_segments) saved_segments,SUM(review_events) review_events,
            SUM(practice_completions) practice_completions,SUM(practice_reopens) practice_reopens
        FROM (
          SELECT TIMESTAMP(DATE_FORMAT(f.created_at,'%Y-%m-%d %H:00:00')) bucket,COUNT(*) collections,0 saved_segments,
              0 review_events,0 practice_completions,0 practice_reopens FROM fragments f WHERE
        """+F+"""
          GROUP BY bucket
          UNION ALL
          SELECT TIMESTAMP(DATE_FORMAT(s.created_at,'%Y-%m-%d %H:00:00')),0,COUNT(*),0,0,0 FROM knowledge_segments s
          WHERE s.user_id=#{owner} AND s.created_at>=#{p.utcStart} AND s.created_at<#{p.utcEnd} AND s.created_at<=#{p.utcAsOf} GROUP BY 1
          UNION ALL
          SELECT TIMESTAMP(DATE_FORMAT(e.reviewed_at,'%Y-%m-%d %H:00:00')),0,0,COUNT(*),0,0
        """+R+"""
          GROUP BY 1
          UNION ALL
          SELECT TIMESTAMP(DATE_FORMAT(e.occurred_at,'%Y-%m-%d %H:00:00')),0,0,0,
              SUM(e.event_kind='PRACTICE_COMPLETED'),SUM(e.event_kind='PRACTICE_REOPENED')
        """+A+"""
          GROUP BY 1
        ) daily GROUP BY bucket ORDER BY bucket
        """) @Options(timeout=5)
    List<Bucket> buckets(@Param("owner")long owner,@Param("p")ReportPeriod period);
}

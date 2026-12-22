package com.fragpicker.review;

import java.time.*;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface DailyRecapMapper {
    record Saved(long segmentId,long fragmentId,long startMs,long endMs,String text,LocalDate collectedOn){
        @Override public String toString(){return "RecapSaved[segment="+segmentId+"]";}
    }
    record Due(long cardId,LocalDateTime dueAt){}
    record Activity(long events,long cards){}
    record Forgotten(long cardId,long againCount,long attempts,LocalDateTime lastAgainAt){}
    String SAVED="""
        SELECT s.id AS segment_id,s.fragment_id,s.start_ms,s.end_ms,
          LEFT(COALESCE(NULLIF(TRIM(s.note),''),NULLIF(TRIM(k.display_title),''),NULLIF(TRIM(m.title),''),'已保存知识片段'),200) AS text,f.business_date AS collected_on
        FROM knowledge_segments s JOIN fragments f ON f.id=s.fragment_id AND f.user_id=s.user_id
        LEFT JOIN fragment_knowledge k ON k.fragment_id=f.id AND k.user_id=f.user_id
        LEFT JOIN fragment_video_metadata m ON m.fragment_id=f.id AND m.user_id=f.user_id
        WHERE s.user_id=#{owner}
        """;
    @Select(SAVED+" AND s.created_at>=#{start} AND s.created_at<=#{now} ORDER BY s.created_at DESC,s.id DESC LIMIT 3")
    List<Saved> today(@Param("owner")long owner,@Param("start")LocalDateTime start,@Param("now")LocalDateTime now);
    @Select(SAVED+" AND s.created_at<#{start} ORDER BY s.id DESC LIMIT 200")
    List<Saved> historical(@Param("owner")long owner,@Param("start")LocalDateTime start);
    @Select(SAVED+" AND f.business_date<#{date} AND MONTH(f.business_date)=MONTH(#{date}) AND DAY(f.business_date)=DAY(#{date}) ORDER BY f.business_date DESC,s.id DESC LIMIT 3")
    List<Saved> anniversary(@Param("owner")long owner,@Param("date")LocalDate date);
    String DUE="""
        FROM review_cards c LEFT JOIN review_states s ON s.card_id=c.id AND s.user_id=c.user_id AND s.card_revision=c.revision
        WHERE c.user_id=#{owner} AND c.deleted=FALSE AND c.updated_at<=#{now} AND COALESCE(s.due_at,c.updated_at)<=#{now}
        """;
    @Select("SELECT COUNT(*) "+DUE) long dueCount(@Param("owner")long owner,@Param("now")LocalDateTime now);
    @Select("SELECT c.id AS card_id,COALESCE(s.due_at,c.updated_at) AS due_at "+DUE+" ORDER BY COALESCE(s.due_at,c.updated_at),c.id LIMIT 3")
    List<Due> due(@Param("owner")long owner,@Param("now")LocalDateTime now);
    @Select("""
        SELECT COUNT(*) AS events,COUNT(DISTINCT e.card_id) AS cards FROM review_events e
        JOIN review_cards c ON c.id=e.card_id AND c.user_id=e.user_id AND c.deleted=FALSE
        WHERE e.user_id=#{owner} AND e.reviewed_at>=#{start} AND e.reviewed_at<=#{now}
        """) Activity activity(@Param("owner")long owner,@Param("start")LocalDateTime start,@Param("now")LocalDateTime now);
    @Select("""
        SELECT e.card_id,SUM(e.rating='AGAIN') AS again_count,COUNT(*) AS attempts,
          MAX(CASE WHEN e.rating='AGAIN' THEN e.reviewed_at ELSE NULL END) AS last_again_at
        FROM review_events e JOIN review_cards c ON c.id=e.card_id AND c.user_id=e.user_id AND c.revision=e.card_revision AND c.deleted=FALSE
        WHERE e.user_id=#{owner} AND e.reviewed_at>=#{start} AND e.reviewed_at<=#{now}
        GROUP BY e.card_id HAVING SUM(e.rating='AGAIN')>=2
        ORDER BY again_count DESC,last_again_at DESC,e.card_id LIMIT 3
        """) List<Forgotten> forgotten(@Param("owner")long owner,@Param("start")LocalDateTime start,@Param("now")LocalDateTime now);
}

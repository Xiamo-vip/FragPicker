package com.fragpicker.review;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ReviewScheduleMapper {
    record StoredState(long cardId,long cardRevision,String algorithmVersion,String schedulerJson,String cardJson,int reviewCount,int lapseCount,long revision,LocalDateTime updatedAt){}
    record StoredEvent(long id,String eventId,long cardId,long cardRevision,String rating,LocalDateTime reviewedAt,
                       LocalDateTime clientReviewedAt,LocalDateTime receivedAt,String algorithmVersion,String schedulerJson,
                       String cardJson,int sequenceNo,int lapseCount){}
    record DueKey(long id,LocalDateTime dueAt){}
    String EVENT="id,event_id,card_id,card_revision,rating,reviewed_at,client_reviewed_at,received_at,algorithm_version,CAST(scheduler_json AS CHAR) AS scheduler_json,CAST(card_json AS CHAR) AS card_json,sequence_no,lapse_count";
    @Select("SELECT card_id,card_revision,algorithm_version,CAST(scheduler_json AS CHAR) AS scheduler_json,CAST(card_json AS CHAR) AS card_json,review_count,lapse_count,revision,updated_at FROM review_states WHERE user_id=#{owner} AND card_id=#{card}")
    StoredState state(@Param("owner")long owner,@Param("card")long card);
    @Select("SELECT "+EVENT+" FROM review_events WHERE user_id=#{owner} AND event_id=#{event}")
    StoredEvent event(@Param("owner")long owner,@Param("event")String event);
    @Select("SELECT "+EVENT+" FROM review_events WHERE user_id=#{owner} AND card_id=#{card} AND card_revision=#{revision} ORDER BY reviewed_at,event_id LIMIT 10001")
    List<StoredEvent> replay(@Param("owner")long owner,@Param("card")long card,@Param("revision")long revision);
    @Select("SELECT "+EVENT+" FROM review_events WHERE user_id=#{owner} AND card_id=#{card} AND card_revision=#{revision} ORDER BY reviewed_at DESC,event_id DESC LIMIT 1")
    StoredEvent latest(@Param("owner")long owner,@Param("card")long card,@Param("revision")long revision);
    @Select("<script>SELECT "+EVENT+" FROM review_events WHERE user_id=#{owner} AND card_id=#{card} <if test=\"before != null\">AND id &lt; #{before}</if> ORDER BY id DESC LIMIT #{limit}</script>")
    List<StoredEvent> history(@Param("owner")long owner,@Param("card")long card,@Param("before")Long before,@Param("limit")int limit);
    @Insert("""
        INSERT INTO review_events(user_id,event_id,card_id,card_revision,rating,reviewed_at,client_reviewed_at,received_at,
            algorithm_version,scheduler_json,card_json,sequence_no,lapse_count)
        VALUES(#{owner},#{e.eventId},#{e.cardId},#{e.cardRevision},#{e.rating},#{e.reviewedAt},#{e.clientReviewedAt},#{e.receivedAt},
            #{e.algorithmVersion},#{e.schedulerJson},#{e.cardJson},#{e.sequenceNo},#{e.lapseCount})
        """) void insert(@Param("owner")long owner,@Param("e")StoredEvent e);
    @Update("""
        UPDATE review_events SET card_json=#{json},sequence_no=#{sequence},lapse_count=#{lapses}
        WHERE user_id=#{owner} AND id=#{id}
        """) int result(@Param("owner")long owner,@Param("id")long id,@Param("json")String json,@Param("sequence")int sequence,@Param("lapses")int lapses);
    @Insert("""
        INSERT INTO review_states(card_id,user_id,card_revision,algorithm_version,scheduler_json,card_json,state,step,stability,difficulty,
            due_at,last_review_at,review_count,lapse_count,revision,updated_at)
        VALUES(#{card},#{owner},#{cardRevision},#{version},#{configuration},#{v.cardJson},#{v.state},#{v.step},#{v.stability},#{v.difficulty},
            #{due},#{last},#{count},#{lapses},#{revision},#{now})
        ON DUPLICATE KEY UPDATE card_revision=#{cardRevision},algorithm_version=#{version},scheduler_json=#{configuration},card_json=#{v.cardJson},
            state=#{v.state},step=#{v.step},stability=#{v.stability},difficulty=#{v.difficulty},due_at=#{due},last_review_at=#{last},
            review_count=#{count},lapse_count=#{lapses},revision=#{revision},updated_at=#{now}
        """) void save(@Param("owner")long owner,@Param("card")long card,@Param("cardRevision")long cardRevision,@Param("version")String version,@Param("configuration")String configuration,
                       @Param("v")FsrsEngine.Value value,@Param("due")LocalDateTime due,@Param("last")LocalDateTime last,
                       @Param("count")int count,@Param("lapses")int lapses,@Param("revision")long revision,@Param("now")LocalDateTime now);
    @Select("""
        <script>SELECT c.id,COALESCE(s.due_at,c.updated_at) AS due_at FROM review_cards c
        LEFT JOIN review_states s ON s.card_id=c.id AND s.user_id=c.user_id AND s.card_revision=c.revision
        WHERE c.user_id=#{owner} AND c.deleted=FALSE AND c.updated_at &lt;= #{asOf} AND COALESCE(s.due_at,c.updated_at) &lt;= #{asOf}
        <if test="afterDue != null">AND (COALESCE(s.due_at,c.updated_at)>#{afterDue} OR (COALESCE(s.due_at,c.updated_at)=#{afterDue} AND c.id>#{afterId}))</if>
        ORDER BY COALESCE(s.due_at,c.updated_at),c.id LIMIT #{limit}</script>
        """) List<DueKey> due(@Param("owner")long owner,@Param("asOf")LocalDateTime asOf,@Param("afterDue")LocalDateTime afterDue,@Param("afterId")Long afterId,@Param("limit")int limit);
    @Delete("DELETE FROM review_events WHERE user_id=#{owner} AND card_id=#{card}") int deleteEvents(@Param("owner")long owner,@Param("card")long card);
    @Delete("DELETE FROM review_states WHERE user_id=#{owner} AND card_id=#{card}") int deleteState(@Param("owner")long owner,@Param("card")long card);
}

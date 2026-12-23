package com.fragpicker.learning.action;

import java.time.*;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ActionMapper {
    record Row(long id,long fragmentId,long segmentId,String requestHash,String sourceFingerprint,Long sourceRevision,
        String title,String description,LocalDate dueDate,String status,String resultNote,String origin,long revision,
        LocalDateTime completedAt,LocalDateTime deletedAt,LocalDateTime createdAt,LocalDateTime updatedAt,
        String suggestionVersion,Integer suggestionIndex,String suggestionFingerprint){
        @Override public String toString(){return "ActionRow[id="+id+"]";}
    }
    record Receipt(long actionId,String commandKind,String requestHash,long expectedRevision,long resultRevision,boolean applied){}
    record Event(long id,long actionId,String eventKind,String provenance,long actionRevision,long sourceRevision,
        String sourceFingerprint,LocalDateTime occurredAt,LocalDateTime receivedAt,LocalDate businessDate,String businessZone){}
    record Counts(long openActions,long completedActions,long overdueActions,long recordedCompletions,long recordedReopens){}
    String FIELDS="id,fragment_id,segment_id,request_hash,source_fingerprint,source_revision,title,description,due_date,status,result_note,origin,revision,completed_at,deleted_at,created_at,updated_at,suggestion_version,suggestion_index,suggestion_fingerprint ";
    @Select("SELECT "+FIELDS+"FROM action_items WHERE user_id=#{owner} AND request_key=#{key}")
    Row byRequest(@Param("owner")long owner,@Param("key")String key);
    @Select("SELECT "+FIELDS+"FROM action_items WHERE user_id=#{owner} AND id=#{id}")
    Row getAction(@Param("owner")long owner,@Param("id")long id);
    @Select("SELECT "+FIELDS+"FROM action_items WHERE user_id=#{owner} AND id=#{id} FOR UPDATE")
    Row lockAction(@Param("owner")long owner,@Param("id")long id);
    @Select("<script>SELECT "+FIELDS+"""
        FROM action_items WHERE user_id=#{owner} AND deleted_at IS NULL
        <if test="status != null">AND status=#{status}</if>
        <if test="fragment != null">AND fragment_id=#{fragment}</if><if test="segment != null">AND segment_id=#{segment}</if>
        <if test="topic != null">AND EXISTS(SELECT 1 FROM learning_topic_fragments m JOIN learning_topics t ON t.id=m.topic_id AND t.user_id=m.user_id AND t.deleted_at IS NULL WHERE m.user_id=#{owner} AND m.topic_id=#{topic} AND m.fragment_id=action_items.fragment_id)</if>
        <if test="overdue != null">AND (status='OPEN' AND due_date IS NOT NULL AND due_date &lt; #{today})=#{overdue}</if>
        <if test="before != null">AND id &lt; #{before}</if> ORDER BY id DESC LIMIT #{limit}</script>
        """)
    @Options(timeout=5)
    List<Row> pageActions(@Param("owner")long owner,@Param("status")String status,@Param("fragment")Long fragment,@Param("segment")Long segment,@Param("topic")Long topic,@Param("overdue")Boolean overdue,@Param("today")LocalDate today,@Param("before")Long before,@Param("limit")int limit);
    @Insert("""
        INSERT INTO action_items(user_id,fragment_id,segment_id,request_key,request_hash,source_fingerprint,source_revision,
            title,description,due_date,status,result_note,origin,created_at,updated_at)
        VALUES(#{owner},#{source.fragmentId},#{source.segmentId},#{key},#{hash},#{source.inputFingerprint},#{source.segmentRevision},
            #{title},#{description},#{due},'OPEN','','USER_CREATED',#{now},#{now})
        """)
    void insertAction(@Param("owner")long owner,@Param("key")String key,@Param("hash")String hash,@Param("source")ActionSourceService.Preview source,
        @Param("title")String title,@Param("description")String description,@Param("due")LocalDate due,@Param("now")LocalDateTime now);
    @Insert("""
        INSERT INTO action_items(user_id,fragment_id,segment_id,request_key,request_hash,source_fingerprint,source_revision,
            title,description,due_date,status,result_note,origin,suggestion_version,suggestion_index,suggestion_fingerprint,created_at,updated_at)
        VALUES(#{owner},#{source.fragmentId},#{source.segmentId},#{key},#{hash},#{source.inputFingerprint},#{source.segmentRevision},
            #{title},#{description},#{due},'OPEN','','USER_REVIEWED_LOCAL',#{version},#{candidate.index},#{candidate.candidateFingerprint},#{now},#{now})
        """)
    void insertFromSuggestion(@Param("owner")long owner,@Param("key")String key,@Param("hash")String hash,@Param("source")ActionSourceService.Preview source,
        @Param("title")String title,@Param("description")String description,@Param("due")LocalDate due,@Param("version")String version,
        @Param("candidate")ActionSuggestions.Candidate candidate,@Param("now")LocalDateTime now);
    @Insert("""
        INSERT INTO action_items(user_id,fragment_id,segment_id,request_key,request_hash,source_fingerprint,source_revision,
            title,description,due_date,status,result_note,origin,suggestion_version,suggestion_index,suggestion_fingerprint,created_at,updated_at)
        VALUES(#{owner},#{source.fragmentId},#{source.segmentId},#{key},#{hash},#{source.inputFingerprint},#{source.segmentRevision},
            #{title},#{description},#{due},'OPEN','','USER_REVIEWED_MODEL',#{version},#{index},#{candidate},#{now},#{now})
        """)
    void insertModelAction(@Param("owner")long owner,@Param("key")String key,@Param("hash")String hash,@Param("source")ActionSourceService.Preview source,
        @Param("title")String title,@Param("description")String description,@Param("due")LocalDate due,@Param("version")String version,
        @Param("index")int index,@Param("candidate")String candidate,@Param("now")LocalDateTime now);
    @Insert("INSERT INTO action_model_origins(action_id,user_id,segment_id,fragment_id,job_id,job_revision,candidate_index,candidate_fingerprint,created_at) VALUES(#{action},#{owner},#{source.segmentId},#{source.fragmentId},#{job},#{revision},#{index},#{candidate},#{now})")
    void insertModelOrigin(@Param("owner")long owner,@Param("action")long action,@Param("source")ActionSourceService.Preview source,@Param("job")long job,@Param("revision")long revision,@Param("index")int index,@Param("candidate")String candidate,@Param("now")LocalDateTime now);
    @Delete("DELETE FROM action_model_origins WHERE user_id=#{owner} AND action_id=#{id}")
    void clearModelOrigin(@Param("owner")long owner,@Param("id")long id);
    @Update("UPDATE action_items SET title=#{title},description=#{description},due_date=#{due},result_note=#{note},revision=revision+1,updated_at=#{now} WHERE user_id=#{owner} AND id=#{id}")
    void updateText(@Param("owner")long owner,@Param("id")long id,@Param("title")String title,@Param("description")String description,@Param("due")LocalDate due,@Param("note")String note,@Param("now")LocalDateTime now);
    @Update("UPDATE action_items SET status=#{status},result_note=#{note},completed_at=#{completed},revision=revision+1,updated_at=#{now} WHERE user_id=#{owner} AND id=#{id}")
    void updateState(@Param("owner")long owner,@Param("id")long id,@Param("status")String status,@Param("note")String note,@Param("completed")LocalDateTime completed,@Param("now")LocalDateTime now);
    @Update("UPDATE action_items SET source_fingerprint=#{source.inputFingerprint},source_revision=#{source.segmentRevision},revision=revision+1,updated_at=#{now} WHERE user_id=#{owner} AND id=#{id}")
    void updateSource(@Param("owner")long owner,@Param("id")long id,@Param("source")ActionSourceService.Preview source,@Param("now")LocalDateTime now);
    @Select("SELECT action_id,command_kind,request_hash,expected_revision,result_revision,applied FROM action_event_receipts WHERE user_id=#{owner} AND event_key=#{key}")
    Receipt receiptByKey(@Param("owner")long owner,@Param("key")String key);
    @Insert("INSERT INTO action_event_receipts(user_id,event_key,action_id,command_kind,request_hash,expected_revision,result_revision,applied,received_at) VALUES(#{owner},#{key},#{id},#{kind},#{hash},#{expected},#{result},#{applied},#{now})")
    void insertReceipt(@Param("owner")long owner,@Param("key")String key,@Param("id")long id,@Param("kind")String kind,@Param("hash")String hash,@Param("expected")long expected,@Param("result")long result,@Param("applied")boolean applied,@Param("now")LocalDateTime now);
    @Insert("""
        INSERT INTO learning_events(user_id,action_id,event_key,event_kind,provenance,action_revision,source_revision,source_fingerprint,occurred_at,received_at,business_date,business_zone)
        VALUES(#{owner},#{row.id},#{key},#{kind},'USER_REPORTED',#{revision},#{row.sourceRevision},#{row.sourceFingerprint},#{at},#{at},#{date},'Asia/Shanghai')
        """)
    void insertLearningEvent(@Param("owner")long owner,@Param("row")Row row,@Param("key")String key,@Param("kind")String kind,@Param("revision")long revision,@Param("at")LocalDateTime at,@Param("date")LocalDate date);
    @Select("""
        <script>SELECT e.id,e.action_id,e.event_kind,e.provenance,e.action_revision,e.source_revision,e.source_fingerprint,e.occurred_at,e.received_at,e.business_date,e.business_zone
        FROM learning_events e JOIN action_items a ON a.id=e.action_id AND a.user_id=e.user_id AND a.deleted_at IS NULL
        WHERE e.user_id=#{owner}<if test="from != null"> AND e.business_date &gt;= #{from}</if><if test="to != null"> AND e.business_date &lt;= #{to}</if>
        <if test="before != null"> AND e.id &lt; #{before}</if> ORDER BY e.id DESC LIMIT #{limit}</script>
        """)
    List<Event> pageEvents(@Param("owner")long owner,@Param("from")LocalDate from,@Param("to")LocalDate to,@Param("before")Long before,@Param("limit")int limit);
    @Select("""
        SELECT COALESCE(SUM(status='OPEN'),0) open_actions,COALESCE(SUM(status='COMPLETED'),0) completed_actions,
            COALESCE(SUM(status='OPEN' AND due_date<#{today}),0) overdue_actions,
            (SELECT COUNT(*) FROM learning_events WHERE user_id=#{owner} AND event_kind='PRACTICE_COMPLETED') recorded_completions,
            (SELECT COUNT(*) FROM learning_events WHERE user_id=#{owner} AND event_kind='PRACTICE_REOPENED') recorded_reopens
        FROM action_items WHERE user_id=#{owner} AND deleted_at IS NULL
        """)
    Counts counts(@Param("owner")long owner,@Param("today")LocalDate today);
    @Delete("DELETE FROM learning_events WHERE user_id=#{owner} AND action_id=#{id}")
    void clearLearningEvents(@Param("owner")long owner,@Param("id")long id);
    @Update("UPDATE action_items SET title='',description='',result_note='',due_date=NULL,status='OPEN',completed_at=NULL,source_fingerprint=NULL,source_revision=NULL,suggestion_version=NULL,suggestion_index=NULL,suggestion_fingerprint=NULL,deleted_at=#{now},updated_at=#{now},revision=revision+1 WHERE user_id=#{owner} AND id=#{id}")
    void tombstone(@Param("owner")long owner,@Param("id")long id,@Param("now")LocalDateTime now);
}

package com.fragpicker.learning.plan;

import java.time.*;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface LearningPlanMapper {
    record Row(long id,long topicId,String requestHash,String inputHash,String requestJson,String algorithmVersion,
               LocalDate startDate,int days,int dailySeconds,int originalStepCount,long revision,boolean deleted,LocalDateTime createdAt,LocalDateTime updatedAt) {
        @Override public String toString(){return "LearningPlanRow[id="+id+"]";}
    }
    record Step(long id,int ordinal,int dayNo,String stepKind,String materialKey,long fragmentId,Long segmentId,Long cardId,
                int estimatedSeconds,boolean completed,LocalDateTime completedAt) {}
    record Event(long stepId,long expectedRevision,boolean completed,boolean applied) {}
    String FIELDS="p.id,p.topic_id,p.request_hash,p.input_hash,CAST(p.request_json AS CHAR) request_json,p.algorithm_version,p.start_date,p.days,p.daily_seconds,p.original_step_count,p.revision,p.deleted,p.created_at,p.updated_at";
    @Select("SELECT "+FIELDS+" FROM learning_plans p WHERE p.user_id=#{owner} AND p.request_key=#{key}")
    Row byRequest(@Param("owner")long owner,@Param("key")String key);
    @Select("SELECT "+FIELDS+" FROM learning_plans p JOIN learning_topics t ON t.id=p.topic_id AND t.user_id=p.user_id AND t.deleted_at IS NULL WHERE p.user_id=#{owner} AND p.id=#{id}")
    Row get(@Param("owner")long owner,@Param("id")long id);
    @Select("SELECT "+FIELDS+" FROM learning_plans p JOIN learning_topics t ON t.id=p.topic_id AND t.user_id=p.user_id AND t.deleted_at IS NULL WHERE p.user_id=#{owner} AND p.id=#{id} FOR UPDATE")
    Row lock(@Param("owner")long owner,@Param("id")long id);
    @Select("<script>SELECT "+FIELDS+" "+"""
        FROM learning_plans p JOIN learning_topics t ON t.id=p.topic_id AND t.user_id=p.user_id AND t.deleted_at IS NULL
        WHERE p.user_id=#{owner} AND p.deleted=FALSE
        <if test="topic != null">AND p.topic_id=#{topic}</if><if test="before != null">AND p.id &lt; #{before}</if>
        ORDER BY p.id DESC LIMIT #{limit}</script>
        """)
    List<Row> page(@Param("owner")long owner,@Param("topic")Long topic,@Param("before")Long before,@Param("limit")int limit);
    @Insert("""
        INSERT INTO learning_plans(user_id,topic_id,request_key,request_hash,input_hash,request_json,algorithm_version,
            start_date,days,daily_seconds,original_step_count,created_at,updated_at)
        VALUES(#{owner},#{topic},#{key},#{requestHash},#{inputHash},#{request},#{version},#{start},#{days},#{daily},#{count},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """)
    void insert(@Param("owner")long owner,@Param("topic")long topic,@Param("key")String key,@Param("requestHash")String requestHash,@Param("inputHash")String inputHash,
        @Param("request")String request,@Param("version")String version,@Param("start")LocalDate start,@Param("days")int days,@Param("daily")int daily,@Param("count")int count);
    @Insert("""
        INSERT INTO learning_steps(user_id,plan_id,ordinal,day_no,step_kind,material_key,fragment_id,segment_id,card_id,estimated_seconds)
        VALUES(#{owner},#{plan},#{s.ordinal},#{s.day},#{s.kind},#{s.materialKey},#{m.fragmentId},#{m.segmentId},#{s.cardId},#{s.estimatedSeconds})
        """)
    void insertStep(@Param("owner")long owner,@Param("plan")long plan,@Param("s")LearningPlan.StepSpec spec,@Param("m")LearningPlan.Material material);
    String STEP="SELECT id,ordinal,day_no,step_kind,material_key,fragment_id,segment_id,card_id,estimated_seconds,completed,completed_at FROM learning_steps WHERE user_id=#{owner} AND plan_id=#{plan}";
    @Select(STEP+" ORDER BY ordinal LIMIT 600")
    List<Step> steps(@Param("owner")long owner,@Param("plan")long plan);
    @Select(STEP+" AND id=#{id}")
    Step findStep(@Param("owner")long owner,@Param("plan")long plan,@Param("id")long id);
    @Update("UPDATE learning_plans SET revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{owner} AND id=#{plan} AND deleted=FALSE")
    void touch(@Param("owner")long owner,@Param("plan")long plan);
    @Update("UPDATE learning_steps SET completed=#{completed},completed_at=IF(#{completed},UTC_TIMESTAMP(3),NULL) WHERE user_id=#{owner} AND plan_id=#{plan} AND id=#{id}")
    void complete(@Param("owner")long owner,@Param("plan")long plan,@Param("id")long id,@Param("completed")boolean completed);
    @Select("SELECT step_id,expected_revision,completed,applied FROM learning_step_events WHERE user_id=#{owner} AND event_key=#{key}")
    Event findEvent(@Param("owner")long owner,@Param("key")String key);
    @Insert("INSERT INTO learning_step_events(user_id,event_key,step_id,expected_revision,completed,applied,received_at) VALUES(#{owner},#{key},#{step},#{revision},#{completed},#{applied},UTC_TIMESTAMP(3))")
    void insertEvent(@Param("owner")long owner,@Param("key")String key,@Param("step")long step,@Param("revision")long revision,@Param("completed")boolean completed,@Param("applied")boolean applied);
    @Delete("DELETE FROM learning_steps WHERE user_id=#{owner} AND plan_id=#{plan}")
    void clear(@Param("owner")long owner,@Param("plan")long plan);
    @Update("UPDATE learning_plans SET deleted=TRUE,request_json=NULL,revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{owner} AND id=#{plan} AND deleted=FALSE")
    void tombstone(@Param("owner")long owner,@Param("plan")long plan);
}

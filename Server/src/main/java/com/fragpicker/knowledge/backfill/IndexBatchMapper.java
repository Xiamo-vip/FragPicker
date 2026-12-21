package com.fragpicker.knowledge.backfill;

import java.time.*;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface IndexBatchMapper {
    record Batch(long id,long userId,String selectionJson,LocalDate fromDate,LocalDate toDate,String state,long revision,
        String errorCode,LocalDateTime dueAt,LocalDateTime expiresAt,LocalDateTime createdAt,LocalDateTime updatedAt,LocalDateTime completedAt) {}
    record Item(long id,int ordinal,Long fragmentId,Long taskId,String state,int attempt,String reason) {}
    record DisplayItem(int ordinal,Long fragmentId,String title,LocalDate businessDate,Long taskId,String state,int attempt,String reason) {}
    record Candidate(long fragmentId,String status,String stage,String modelId,Long backfillId) {}
    record Counts(int total,int queued,int active,int succeeded,int failed,int skipped,int cancelled) {}
    record Pick(long id,long userId) {}
    String BATCH="id,user_id,selection_json,from_date,to_date,state,revision,error_code,due_at,expires_at,created_at,updated_at,completed_at";
    String ITEM="id,ordinal,fragment_id,task_id,state,attempt,reason";
    @Select("SELECT "+BATCH+" FROM index_backfill_batches WHERE user_id=#{owner} AND id=#{id}")
    Batch get(@Param("owner")long owner,@Param("id")long id);
    @Select("SELECT "+BATCH+" FROM index_backfill_batches WHERE user_id=#{owner} AND id=#{id} FOR UPDATE")
    Batch lock(@Param("owner")long owner,@Param("id")long id);
    @Select("SELECT "+BATCH+" FROM index_backfill_batches WHERE user_id=#{owner} AND idempotency_key=#{key}")
    Batch prior(@Param("owner")long owner,@Param("key")String key);
    @Select("SELECT "+BATCH+" FROM index_backfill_batches WHERE user_id=#{owner} AND id>#{after} ORDER BY id LIMIT #{limit}")
    List<Batch> list(@Param("owner")long owner,@Param("after")long after,@Param("limit")int limit);
    @Select("SELECT id FROM index_backfill_batches WHERE active_owner=#{owner}") Long active(long owner);
    @Select("SELECT UTC_TIMESTAMP(3)") LocalDateTime now();
    @Insert("""
        INSERT INTO index_backfill_batches(user_id,idempotency_key,selection_json,from_date,to_date,expires_at)
        VALUES(#{owner},#{key},#{selection},#{from},#{to},TIMESTAMPADD(MINUTE,15,UTC_TIMESTAMP(3)))
        """)
    void insert(@Param("owner")long owner,@Param("key")String key,@Param("selection")String selection,
        @Param("from")LocalDate from,@Param("to")LocalDate to);
    @Select("SELECT LAST_INSERT_ID()") long inserted();
    @Select("""
        <script>SELECT f.id AS fragment_id,f.status,j.stage,i.model_id,j.index_backfill_id AS backfill_id
        FROM fragments f LEFT JOIN ingestion_jobs j ON j.fragment_id=f.id AND j.user_id=f.user_id
        LEFT JOIN fragment_indexes i ON i.fragment_id=f.id AND i.user_id=f.user_id
        WHERE f.user_id=#{owner} AND f.business_date BETWEEN #{from} AND #{to}
        <if test='ids != null'>AND f.id IN <foreach collection='ids' item='id' open='(' separator=',' close=')'>#{id}</foreach></if>
        ORDER BY f.id LIMIT 1001</script>
        """)
    List<Candidate> candidates(@Param("owner")long owner,@Param("from")LocalDate from,@Param("to")LocalDate to,@Param("ids")List<Long> ids);
    @Insert("INSERT INTO index_backfill_items(batch_id,ordinal,fragment_id,state,reason) VALUES(#{batch},#{ordinal},#{video},#{state},#{reason})")
    void item(@Param("batch")long batch,@Param("ordinal")int ordinal,@Param("video")long video,@Param("state")String state,@Param("reason")String reason);
    @Select("SELECT "+ITEM+" FROM index_backfill_items WHERE batch_id=#{batch} AND state='ACTIVE'") Item current(long batch);
    @Select("SELECT "+ITEM+" FROM index_backfill_items WHERE batch_id=#{batch} AND ordinal=#{ordinal}")
    Item itemAt(@Param("batch")long batch,@Param("ordinal")int ordinal);
    @Select("SELECT "+ITEM+" FROM index_backfill_items WHERE batch_id=#{batch} AND state='QUEUED' ORDER BY ordinal LIMIT 1") Item nextItem(long batch);
    @Select("""
        SELECT x.ordinal,x.fragment_id,LEFT(COALESCE(k.display_title,m.title),256) AS title,f.business_date,
            x.task_id,x.state,x.attempt,x.reason FROM index_backfill_items x
        JOIN index_backfill_batches b ON b.id=x.batch_id
        LEFT JOIN fragments f ON f.id=x.fragment_id AND f.user_id=b.user_id
        LEFT JOIN fragment_knowledge k ON k.fragment_id=f.id AND k.user_id=b.user_id
        LEFT JOIN fragment_video_metadata m ON m.fragment_id=f.id AND m.user_id=b.user_id
        WHERE x.batch_id=#{batch} AND x.ordinal>#{after} ORDER BY x.ordinal LIMIT #{limit}
        """)
    List<DisplayItem> items(@Param("batch")long batch,@Param("after")int after,@Param("limit")int limit);
    @Select("""
        SELECT COUNT(*) AS total,COALESCE(SUM(state='QUEUED'),0) AS queued,COALESCE(SUM(state='ACTIVE'),0) AS active,
        COALESCE(SUM(state='SUCCEEDED'),0) AS succeeded,COALESCE(SUM(state='FAILED'),0) AS failed,
        COALESCE(SUM(state='SKIPPED'),0) AS skipped,COALESCE(SUM(state='CANCELLED'),0) AS cancelled
        FROM index_backfill_items WHERE batch_id=#{batch}
        """) Counts counts(long batch);
    @Update("""
        UPDATE index_backfill_batches SET state=#{state},revision=revision+1,error_code=NULL,updated_at=UTC_TIMESTAMP(3),due_at=UTC_TIMESTAMP(3),
        active_owner=CASE WHEN #{state} IN ('PENDING','RUNNING','PAUSED') THEN user_id ELSE NULL END,
        completed_at=CASE WHEN #{state} IN ('COMPLETED','COMPLETED_WITH_ERRORS','CANCELLED') THEN UTC_TIMESTAMP(3) ELSE NULL END
        WHERE id=#{id}
        """) int state(@Param("id")long id,@Param("state")String state);
    @Update("UPDATE index_backfill_batches SET revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE id=#{id}") int changed(long id);
    @Update("UPDATE index_backfill_batches SET due_at=TIMESTAMPADD(SECOND,#{seconds},UTC_TIMESTAMP(3)) WHERE id=#{id}")
    int delay(@Param("id")long id,@Param("seconds")int seconds);
    @Update("UPDATE index_backfill_batches SET error_code=#{error},due_at=TIMESTAMPADD(SECOND,30,UTC_TIMESTAMP(3)),updated_at=UTC_TIMESTAMP(3) WHERE id=#{id}")
    int error(@Param("id")long id,@Param("error")String error);
    @Update("UPDATE index_backfill_batches SET error_code=NULL,updated_at=UTC_TIMESTAMP(3) WHERE id=#{id} AND error_code IS NOT NULL")
    int clearError(long id);
    @Update("""
        UPDATE index_backfill_items SET state=#{state},task_id=#{task},reason=#{reason},
        active_batch=CASE WHEN #{state}='ACTIVE' THEN batch_id ELSE NULL END,updated_at=UTC_TIMESTAMP(3) WHERE id=#{id}
        """) int finish(@Param("id")long id,@Param("state")String state,@Param("task")Long task,@Param("reason")String reason);
    @Update("UPDATE index_backfill_items SET state='QUEUED',task_id=NULL,reason=NULL,attempt=attempt+1,updated_at=UTC_TIMESTAMP(3) WHERE id=#{id} AND state IN ('FAILED','SKIPPED')")
    int retry(long id);
    @Update("UPDATE index_backfill_items SET state='CANCELLED',reason='BATCH_CANCELLED',updated_at=UTC_TIMESTAMP(3) WHERE batch_id=#{batch} AND state='QUEUED'")
    int cancelRemaining(long batch);
    @Select("SELECT id,user_id FROM index_backfill_batches WHERE state IN ('PENDING','RUNNING') AND due_at<=UTC_TIMESTAMP(3) ORDER BY due_at,id LIMIT 1") Pick next();
}

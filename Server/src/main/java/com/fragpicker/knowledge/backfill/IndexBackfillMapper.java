package com.fragpicker.knowledge.backfill;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface IndexBackfillMapper {
    record Task(long id,long fragmentId,String kind,String origin,String state,long revision,int attempts,int processedChunks,int totalChunks,
                String errorCode,LocalDateTime createdAt,LocalDateTime updatedAt,LocalDateTime completedAt) {}
    record Target(long jobId,String stage,String status,String modelId,Long backfillId) {}
    String FIELDS="id,fragment_id,kind,origin,state,revision,attempts,processed_chunks,total_chunks,error_code,created_at,updated_at,completed_at";
    @Select("SELECT "+FIELDS+" FROM backfill_jobs WHERE user_id=#{owner} AND id=#{id}")
    Task get(@Param("owner") long owner,@Param("id") long id);
    @Select("SELECT "+FIELDS+" FROM backfill_jobs WHERE user_id=#{owner} AND id=#{id} FOR UPDATE")
    Task lock(@Param("owner") long owner,@Param("id") long id);
    @Select("SELECT "+FIELDS+" FROM backfill_jobs WHERE user_id=#{owner} AND idempotency_key=#{key}")
    Task prior(@Param("owner") long owner,@Param("key") String key);
    @Select("SELECT "+FIELDS+" FROM backfill_jobs WHERE user_id=#{owner} AND id>#{after} ORDER BY id LIMIT #{limit}")
    List<Task> list(@Param("owner") long owner,@Param("after") long after,@Param("limit") int limit);
    @Select("""
        SELECT j.id AS job_id,j.stage,f.status,i.model_id,j.index_backfill_id AS backfill_id
        FROM ingestion_jobs j JOIN fragments f ON f.id=j.fragment_id AND f.user_id=j.user_id
        LEFT JOIN fragment_indexes i ON i.fragment_id=f.id AND i.user_id=f.user_id
        WHERE j.user_id=#{owner} AND j.fragment_id=#{video} FOR UPDATE
        """)
    Target target(@Param("owner") long owner,@Param("video") long video);
    @Insert("INSERT INTO backfill_jobs(user_id,fragment_id,idempotency_key,active_fragment,origin) VALUES(#{owner},#{video},#{key},#{video},#{origin})")
    void insert(@Param("owner") long owner,@Param("video") long video,@Param("key") String key,@Param("origin") String origin);
    @Select("SELECT LAST_INSERT_ID()") long inserted();
    @Update("""
        UPDATE ingestion_jobs SET stage='INDEX_PENDING',index_attempt_count=0,error_code=NULL,
            next_attempt_at=UTC_TIMESTAMP(3),version=version+1,lease_owner=NULL,lease_expires_at=NULL,index_backfill_id=#{task}
        WHERE id=#{job} AND user_id=#{owner} AND index_backfill_id IS NULL AND stage IN ('READY','FAILED')
        """)
    int enqueue(@Param("owner") long owner,@Param("job") long job,@Param("task") long task);
    @Select("SELECT index_backfill_id FROM ingestion_jobs WHERE id=#{job}") Long linked(long job);
    @Update("""
        UPDATE backfill_jobs SET state='RUNNING',revision=revision+1,attempts=attempts+1,processed_chunks=0,total_chunks=0,
            updated_at=UTC_TIMESTAMP(3),error_code=NULL WHERE id=#{id} AND state IN ('PENDING','RUNNING')
        """)
    int running(long id);
    @Update("""
        UPDATE backfill_jobs SET processed_chunks=#{done},total_chunks=#{total},updated_at=UTC_TIMESTAMP(3)
        WHERE id=#{id} AND state='RUNNING'
        """)
    int progress(@Param("id") long id,@Param("done") int done,@Param("total") int total);
    @Update("""
        UPDATE backfill_jobs SET state=#{state},revision=revision+1,error_code=#{error},updated_at=UTC_TIMESTAMP(3),
            active_fragment=CASE WHEN #{state} IN ('PENDING','RUNNING','PAUSED') THEN fragment_id ELSE NULL END,
            completed_at=CASE WHEN #{state} IN ('SUCCEEDED','FAILED','CANCELLED') THEN UTC_TIMESTAMP(3) ELSE NULL END
        WHERE id=#{id}
        """)
    int state(@Param("id") long id,@Param("state") String state,@Param("error") String error);
    @Update("UPDATE ingestion_jobs SET index_backfill_id=NULL WHERE id=#{job}") int unlink(long job);
    @Update("""
        UPDATE ingestion_jobs SET stage='READY',version=version+1,lease_owner=NULL,lease_expires_at=NULL,error_code=NULL,
            index_backfill_id=CASE WHEN #{paused} THEN #{task} ELSE NULL END
        WHERE id=#{job} AND user_id=#{owner} AND index_backfill_id=#{task}
        """)
    int stop(@Param("owner") long owner,@Param("job") long job,@Param("task") long task,@Param("paused") boolean paused);
    @Update("""
        UPDATE ingestion_jobs SET stage='INDEX_PENDING',version=version+1,index_attempt_count=0,
            next_attempt_at=UTC_TIMESTAMP(3),lease_owner=NULL,lease_expires_at=NULL,error_code=NULL
        WHERE id=#{job} AND user_id=#{owner} AND index_backfill_id=#{task} AND stage='READY'
        """)
    int resume(@Param("owner") long owner,@Param("job") long job,@Param("task") long task);
}

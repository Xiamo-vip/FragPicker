package com.fragpicker.ingestion.framebackfill;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface FrameEmbeddingMapper {
    record Job(long id,long userId,long fragmentId,String requestKey,String modelVersion,String state,long revision,long controlRevision,
               int nextIndex,int totalFrames,String snapshotJson,int attempts,String errorCode,String leaseToken,
               LocalDateTime leaseExpiresAt,LocalDateTime dueAt,LocalDateTime createdAt,LocalDateTime updatedAt) {}
    record Frame(long atMs,String sha256,String bucket,String objectKey,long sizeBytes,String currentModel,byte[] currentVector) {}
    String COLS="id,user_id,fragment_id,request_key,model_version,state,revision,control_revision,next_index,total_frames,snapshot_json,attempts,error_code,lease_token,lease_expires_at,due_at,created_at,updated_at";
    @Select("SELECT id FROM fragments WHERE id=#{video} AND user_id=#{owner} AND status='READY' FOR UPDATE")
    Long target(long owner,long video);
    @Select("SELECT "+COLS+" FROM visual_embedding_backfills WHERE user_id=#{owner} AND request_key=#{key}")
    Job prior(long owner,String key);
    @Select("SELECT "+COLS+" FROM visual_embedding_backfills WHERE user_id=#{owner} AND id=#{id}")
    Job get(long owner,long id);
    @Select("SELECT "+COLS+" FROM visual_embedding_backfills WHERE user_id=#{owner} AND id=#{id} FOR UPDATE")
    Job lock(long owner,long id);
    @Select("SELECT "+COLS+" FROM visual_embedding_backfills WHERE user_id=#{owner} AND id>#{after} ORDER BY id LIMIT #{limit}")
    List<Job> page(long owner,long after,int limit);
    @Select("SELECT COUNT(*) FROM visual_embedding_backfills WHERE user_id=#{owner} AND fragment_id=#{video} AND state IN ('PENDING','RUNNING','PAUSED')")
    int active(long owner,long video);
    @Select("""
        SELECT f.at_ms,f.sha256,f.bucket,f.object_key,f.size_bytes,e.model_version AS current_model,e.vector_bytes AS current_vector
        FROM fragment_visual_frames f LEFT JOIN visual_embeddings e
        ON e.fragment_id=f.fragment_id AND e.user_id=f.user_id AND e.at_ms=f.at_ms AND e.status='OK'
        WHERE f.user_id=#{owner} AND f.fragment_id=#{video} ORDER BY f.at_ms LIMIT 61
        """)
    List<Frame> frames(long owner,long video);
    @Insert("""
        INSERT INTO visual_embedding_backfills(user_id,fragment_id,active_fragment,request_key,model_version,total_frames,snapshot_json,due_at,created_at,updated_at)
        VALUES(#{owner},#{video},#{video},#{key},#{model},#{count},#{snapshot},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """)
    void insert(long owner,long video,String key,String model,int count,String snapshot);
    @Select("SELECT LAST_INSERT_ID()") long inserted();
    @Select("SELECT "+COLS+" FROM visual_embedding_backfills WHERE (state='PENDING' AND due_at<=UTC_TIMESTAMP(3)) OR (state='RUNNING' AND lease_expires_at<=UTC_TIMESTAMP(3)) ORDER BY due_at,id LIMIT 1 FOR UPDATE SKIP LOCKED")
    Job next();
    @Update("UPDATE visual_embedding_backfills SET state='RUNNING',attempts=attempts+1,revision=revision+1,lease_token=#{token},lease_expires_at=TIMESTAMPADD(SECOND,180,UTC_TIMESTAMP(3)),updated_at=UTC_TIMESTAMP(3) WHERE id=#{id}")
    int claim(long id,String token);
    @Update("UPDATE visual_embedding_backfills SET state=#{state},active_fragment=CASE WHEN #{state} IN ('PENDING','RUNNING','PAUSED') THEN fragment_id ELSE NULL END,revision=revision+1,lease_token=NULL,lease_expires_at=NULL,error_code=#{error},due_at=TIMESTAMPADD(SECOND,#{delay},UTC_TIMESTAMP(3)),updated_at=UTC_TIMESTAMP(3) WHERE id=#{id}")
    int state(long id,String state,String error,int delay);
    @Update("UPDATE visual_embedding_backfills SET attempts=0 WHERE id=#{id}") int resetAttempts(long id);
    @Update("UPDATE visual_embedding_backfills SET control_revision=control_revision+1 WHERE id=#{id}") int control(long id);
    @Update("""
        UPDATE visual_embedding_backfills SET next_index=next_index+1,state=#{state},attempts=0,
        active_fragment=CASE WHEN #{state} IN ('PENDING','RUNNING','PAUSED') THEN fragment_id ELSE NULL END,
        revision=revision+1,lease_token=NULL,lease_expires_at=NULL,error_code=NULL,due_at=UTC_TIMESTAMP(3),updated_at=UTC_TIMESTAMP(3)
        WHERE id=#{id} AND state='RUNNING' AND lease_token=#{token} AND lease_expires_at>UTC_TIMESTAMP(3)
        """)
    int advance(long id,String token,String state);
    @Insert("""
        INSERT INTO visual_embeddings(fragment_id,user_id,at_ms,status,model_version,vector_bytes)
        VALUES(#{job.fragmentId},#{job.userId},#{at},'OK',#{job.modelVersion},#{bytes})
        ON DUPLICATE KEY UPDATE status='OK',model_version=VALUES(model_version),vector_bytes=VALUES(vector_bytes)
        """)
    int write(@Param("job") Job job,@Param("at") long at,@Param("bytes") byte[] bytes);
}

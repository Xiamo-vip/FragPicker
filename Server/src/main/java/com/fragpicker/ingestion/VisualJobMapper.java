package com.fragpicker.ingestion;

import com.fragpicker.ingestion.VisualJobStore.*;
import org.apache.ibatis.annotations.*;

@Mapper
public interface VisualJobMapper {
    @Insert("""
        INSERT INTO visual_jobs(fragment_id,user_id,source_sha256,due_at,created_at,updated_at)
        SELECT fragment_id,user_id,sha256,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)
        FROM fragment_stored_media WHERE fragment_id=#{fragment} AND user_id=#{owner} AND kind='VIDEO'
        ON DUPLICATE KEY UPDATE updated_at=visual_jobs.updated_at
        """)
    void enqueue(@Param("owner") long owner, @Param("fragment") long fragment);

    @Select("""
        SELECT fragment_id,user_id,attempts,source_sha256 FROM visual_jobs
        WHERE (status='QUEUED' AND due_at<=UTC_TIMESTAMP(3))
           OR (status='RUNNING' AND lease_expires_at<=UTC_TIMESTAMP(3))
        ORDER BY due_at,fragment_id LIMIT 1 FOR UPDATE SKIP LOCKED
        """)
    Pending lockNext();

    @Update("""
        UPDATE visual_jobs SET status='RUNNING',attempts=attempts+1,lease_token=#{token},
          lease_expires_at=TIMESTAMPADD(MINUTE,15,UTC_TIMESTAMP(3)),updated_at=UTC_TIMESTAMP(3),error_code=NULL
        WHERE fragment_id=#{item.fragmentId} AND user_id=#{item.userId}
        """)
    int claim(@Param("item") Pending item, @Param("token") String token);

    @Update("""
        UPDATE visual_jobs SET status='FAILED',error_code='VISUAL_LEASE_EXHAUSTED',
          lease_token=NULL,lease_expires_at=NULL,updated_at=UTC_TIMESTAMP(3)
        WHERE fragment_id=#{fragmentId} AND user_id=#{userId}
        """)
    int exhaust(Pending item);

    String ACTIVE = """
        WHERE fragment_id=#{lease.fragmentId} AND user_id=#{lease.userId} AND status='RUNNING'
          AND lease_token=#{lease.token} AND lease_expires_at>UTC_TIMESTAMP(3)
        """;

    @Update("UPDATE visual_jobs SET lease_expires_at=TIMESTAMPADD(MINUTE,15,UTC_TIMESTAMP(3)) " + ACTIVE)
    int renew(@Param("lease") Lease lease);

    @Update("""
        UPDATE visual_jobs SET status=#{status},lease_token=NULL,lease_expires_at=NULL,
          updated_at=UTC_TIMESTAMP(3),due_at=TIMESTAMPADD(SECOND,#{delay},UTC_TIMESTAMP(3)),error_code=#{error}
        """ + ACTIVE)
    int finish(@Param("lease") Lease lease, @Param("status") String status,
               @Param("error") String error, @Param("delay") int delay);

    @Insert("""
        INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,
          size_bytes,ocr_status,ocr_text,ocr_evidence,caption_status,caption_model,caption_text)
        VALUES(#{lease.fragmentId},#{lease.userId},#{frame.atMs},#{frame.dHash},#{frame.media.bucket},
          #{frame.media.key},#{frame.media.sha256},#{frame.media.sizeBytes},#{status},#{text},#{evidence},
          COALESCE(#{frame.caption.status},'NOT_REQUESTED'),#{frame.caption.model},#{frame.caption.text})
        """)
    int insert(@Param("lease") Lease lease, @Param("frame") SavedFrame frame,
               @Param("status") String status, @Param("text") String text, @Param("evidence") String evidence);

    @Insert("""
        INSERT INTO visual_embeddings(fragment_id,user_id,at_ms,status,model_version,vector_bytes)
        VALUES(#{lease.fragmentId},#{lease.userId},#{atMs},#{status},#{model},#{bytes})
        """)
    int insertEmbedding(@Param("lease") Lease lease, @Param("atMs") long atMs, @Param("status") String status,
                        @Param("model") String model, @Param("bytes") byte[] bytes);

    @Select("SELECT status FROM visual_jobs WHERE user_id=#{owner} AND fragment_id=#{fragment}")
    String status(@Param("owner") long owner, @Param("fragment") long fragment);

    @Update("""
        UPDATE visual_jobs SET status='CANCELLED',lease_token=NULL,lease_expires_at=NULL,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{owner} AND fragment_id=#{fragment} AND status IN ('QUEUED','RUNNING')
        """)
    int cancel(@Param("owner") long owner, @Param("fragment") long fragment);

    @Update("""
        UPDATE visual_jobs SET status='QUEUED',attempts=0,due_at=UTC_TIMESTAMP(3),
          updated_at=UTC_TIMESTAMP(3),error_code=NULL
        WHERE user_id=#{owner} AND fragment_id=#{fragment} AND status IN ('FAILED','CANCELLED')
        """)
    int retry(@Param("owner") long owner, @Param("fragment") long fragment);
}

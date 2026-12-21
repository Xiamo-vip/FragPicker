package com.fragpicker.knowledge.backfill;

import java.time.LocalDateTime;
import org.apache.ibatis.annotations.*;

@Mapper
public interface VisualIndexRefreshMapper {
    record Candidate(long owner,long video) {}
    record Queue(long revision,long handledRevision,Long observedTaskId) {}
    record Visual(String sourceSha256,LocalDateTime updatedAt) {}
    @Insert("""
        INSERT INTO visual_index_refresh(user_id,fragment_id,visual_epoch) VALUES(#{owner},#{video},#{epoch})
        ON DUPLICATE KEY UPDATE revision=revision+1,due_at=UTC_TIMESTAMP(3),updated_at=UTC_TIMESTAMP(3),
            observed_task_id=CASE WHEN #{epoch} IS NOT NULL AND (visual_epoch IS NULL OR visual_epoch<>#{epoch})
                THEN NULL ELSE observed_task_id END,visual_epoch=COALESCE(#{epoch},visual_epoch),last_reason=NULL
        """)
    void dirty(@Param("owner") long owner,@Param("video") long video,@Param("epoch") LocalDateTime epoch);
    @Select("""
        SELECT user_id AS owner,fragment_id AS video FROM visual_index_refresh
        WHERE revision>handled_revision AND due_at<=UTC_TIMESTAMP(3) ORDER BY due_at,user_id,fragment_id LIMIT 1
        """)
    Candidate next();
    @Select("SELECT revision,handled_revision,observed_task_id FROM visual_index_refresh WHERE user_id=#{owner} AND fragment_id=#{video} FOR UPDATE")
    Queue lock(@Param("owner") long owner,@Param("video") long video);
    @Select("""
        SELECT source_sha256,updated_at FROM visual_jobs WHERE user_id=#{owner} AND fragment_id=#{video}
            AND status IN ('READY','PARTIAL') AND EXISTS(SELECT 1 FROM fragment_visual_frames p
                WHERE p.user_id=#{owner} AND p.fragment_id=#{video} AND p.ocr_status='OK' AND p.ocr_text REGEXP '[[:alnum:]]')
        """)
    Visual visual(@Param("owner") long owner,@Param("video") long video);
    @Select("""
        SELECT COUNT(*) FROM fragment_visual_frames p WHERE p.user_id=#{owner} AND p.fragment_id=#{video}
            AND p.ocr_status='OK' AND p.ocr_text REGEXP '[[:alnum:]]'
            AND NOT EXISTS(SELECT 1 FROM fragment_index_chunks c WHERE c.user_id=p.user_id AND c.fragment_id=p.fragment_id
                AND c.source_kind='OCR' AND c.source_ordinal=p.at_ms AND c.start_ms=p.at_ms AND c.end_ms=p.at_ms)
        """)
    int missing(@Param("owner") long owner,@Param("video") long video);
    @Update("""
        UPDATE visual_index_refresh SET handled_revision=#{revision},observed_task_id=#{task},last_reason=#{reason},updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{owner} AND fragment_id=#{video} AND revision=#{revision}
        """)
    int done(@Param("owner") long owner,@Param("video") long video,@Param("revision") long revision,
             @Param("task") Long task,@Param("reason") String reason);
    @Update("""
        UPDATE visual_index_refresh SET due_at=TIMESTAMPADD(SECOND,#{seconds},UTC_TIMESTAMP(3)),
            observed_task_id=#{task},last_reason=#{reason},updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{owner} AND fragment_id=#{video} AND revision=#{revision}
        """)
    int defer(@Param("owner") long owner,@Param("video") long video,@Param("revision") long revision,
              @Param("task") Long task,@Param("seconds") int seconds,@Param("reason") String reason);
}

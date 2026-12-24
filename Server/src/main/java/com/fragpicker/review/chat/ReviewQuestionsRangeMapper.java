package com.fragpicker.review.chat;

import org.apache.ibatis.annotations.*;

@Mapper
public interface ReviewQuestionsRangeMapper {
    @Select("""
        SELECT CASE WHEN f.status='READY' THEN k.duration_ms
          WHEN f.status='FAILED' AND j.stage='FAILED' AND j.error_code='TINGWU_NO_SPEECH'
            AND j.silent_duration_ms>0 AND v.fragment_id IS NOT NULL THEN j.silent_duration_ms END
        FROM fragments f
        LEFT JOIN ingestion_jobs j ON j.fragment_id=f.id AND j.user_id=f.user_id
        LEFT JOIN fragment_knowledge k ON k.fragment_id=f.id AND k.user_id=f.user_id
        LEFT JOIN fragment_stored_media v ON v.fragment_id=f.id AND v.user_id=f.user_id AND v.kind='VIDEO'
        WHERE f.user_id=#{owner} AND f.id=#{fragment}
        """)
    @Options(timeout=5)
    Long duration(@Param("owner")long owner,@Param("fragment")long fragment);
    @Select("SELECT id FROM fragments WHERE user_id=#{owner} AND id=#{fragment} FOR UPDATE") @Options(timeout=5)
    Long lockVideo(@Param("owner")long owner,@Param("fragment")long fragment);
    @Select("SELECT ordinal FROM fragment_sentences WHERE user_id=#{owner} AND fragment_id=#{fragment} ORDER BY ordinal FOR SHARE") @Options(timeout=5)
    java.util.List<Long> lockTranscript(@Param("owner")long owner,@Param("fragment")long fragment);
    @Select("SELECT fragment_id FROM visual_jobs WHERE user_id=#{owner} AND fragment_id=#{fragment} FOR SHARE") @Options(timeout=5)
    Long lockVisualJob(@Param("owner")long owner,@Param("fragment")long fragment);
    @Select("SELECT at_ms FROM fragment_visual_frames WHERE user_id=#{owner} AND fragment_id=#{fragment} ORDER BY at_ms FOR SHARE") @Options(timeout=5)
    java.util.List<Long> lockFrames(@Param("owner")long owner,@Param("fragment")long fragment);
}

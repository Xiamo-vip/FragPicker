package com.fragpicker.ingestion;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface VisualReadMapper {
    record State(String status, String errorCode, boolean videoStored) {}
    record Row(long atMs, String bucket, String objectKey, String ocrStatus, String ocrText,
               String captionStatus, String captionModel, String captionText) {
        @Override public String toString() { return "VisualRow[REDACTED]"; }
    }

    @Select("""
        SELECT COALESCE(j.status, 'NOT_STARTED') AS status, j.error_code, (m.fragment_id IS NOT NULL) AS video_stored
        FROM fragments f
        LEFT JOIN visual_jobs j ON j.fragment_id=f.id AND j.user_id=f.user_id
        LEFT JOIN fragment_stored_media m ON m.fragment_id=f.id AND m.user_id=f.user_id AND m.kind='VIDEO'
        WHERE f.user_id=#{owner} AND f.id=#{id}
        """)
    State state(@Param("owner") long owner, @Param("id") long id);

    @Select("""
        SELECT at_ms, bucket, object_key, ocr_status, ocr_text, caption_status, caption_model, caption_text
        FROM fragment_visual_frames
        WHERE user_id=#{owner} AND fragment_id=#{id} AND at_ms>#{after}
        ORDER BY at_ms LIMIT #{limit}
        """)
    List<Row> frames(@Param("owner") long owner, @Param("id") long id,
                     @Param("after") long after, @Param("limit") int limit);

    // Two ordered seeks on ix_visual_library, never a full-library ABS(at_ms - time) sort.
    @Select("""
        SELECT at_ms, bucket, object_key, ocr_status, ocr_text, caption_status, caption_model, caption_text
        FROM fragment_visual_frames
        WHERE user_id=#{owner} AND fragment_id=#{id} AND at_ms>=#{at}
        ORDER BY at_ms LIMIT 1
        """)
    Row frameAtOrAfter(@Param("owner") long owner, @Param("id") long id, @Param("at") long at);

    @Select("""
        SELECT at_ms, bucket, object_key, ocr_status, ocr_text, caption_status, caption_model, caption_text
        FROM fragment_visual_frames
        WHERE user_id=#{owner} AND fragment_id=#{id} AND at_ms<#{at}
        ORDER BY at_ms DESC LIMIT 1
        """)
    Row frameBefore(@Param("owner") long owner, @Param("id") long id, @Param("at") long at);

    // One batch per page. Rank only keys, then read bounded excerpts for the winners.
    @Select("""
        <script>
        WITH note_targets AS (
            SELECT at_ms FROM fragment_visual_frames
            WHERE user_id=#{owner} AND fragment_id=#{id} AND at_ms IN
            <foreach collection="times" item="t" open="(" separator="," close=")">#{t}</foreach>
        ), note_ranked AS (
            SELECT p.at_ms, 'KEY_POINT' AS source_kind, k.ordinal, k.start_ms, k.end_ms,
                ROW_NUMBER() OVER (PARTITION BY p.at_ms ORDER BY k.start_ms DESC, k.ordinal) AS rn
            FROM note_targets p JOIN fragment_key_points k ON k.user_id=#{owner} AND k.fragment_id=#{id}
                AND k.start_ms &lt;= p.at_ms AND k.end_ms &gt; p.at_ms
            UNION ALL
            SELECT p.at_ms, 'TRANSCRIPT', s.ordinal, s.start_ms, s.end_ms,
                ROW_NUMBER() OVER (PARTITION BY p.at_ms ORDER BY s.start_ms DESC, s.ordinal)
            FROM note_targets p JOIN fragment_sentences s ON s.user_id=#{owner} AND s.fragment_id=#{id}
                AND s.start_ms &lt;= p.at_ms AND s.end_ms &gt; p.at_ms
        )
        SELECT r.at_ms, r.source_kind, r.ordinal, r.start_ms, r.end_ms,
               LEFT(COALESCE(k.content,s.content),800) AS text,
               CHAR_LENGTH(COALESCE(k.content,s.content)) &gt; 800 AS truncated
        FROM note_ranked r
        LEFT JOIN fragment_key_points k ON r.source_kind='KEY_POINT' AND k.fragment_id=#{id}
            AND k.user_id=#{owner} AND k.ordinal=r.ordinal
        LEFT JOIN fragment_sentences s ON r.source_kind='TRANSCRIPT' AND s.fragment_id=#{id}
            AND s.user_id=#{owner} AND s.ordinal=r.ordinal
        WHERE r.rn=1
        ORDER BY r.at_ms,r.source_kind
        </script>
        """)
    @Options(timeout = 5)
    List<FrameStudyNote.Cue> cues(@Param("owner") long owner, @Param("id") long id,
                                  @Param("times") List<Long> times);
}

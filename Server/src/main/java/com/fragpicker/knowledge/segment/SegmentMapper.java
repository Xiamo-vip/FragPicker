package com.fragpicker.knowledge.segment;

import org.apache.ibatis.annotations.*;
import java.util.List;
import com.fragpicker.knowledge.segment.SegmentService.*;

@Mapper
public interface SegmentMapper {
    String COLUMNS = """
        SELECT s.id, s.fragment_id, s.start_ms, s.end_ms, s.note, s.revision,
            COALESCE(k.display_title, LEFT(m.title, 200), '未命名视频') AS title,s.source_origin
        FROM knowledge_segments s
        LEFT JOIN fragment_knowledge k ON k.fragment_id=s.fragment_id AND k.user_id=s.user_id
        LEFT JOIN fragment_video_metadata m ON m.fragment_id=s.fragment_id AND m.user_id=s.user_id
        WHERE s.user_id=#{user}
        """;

    @Select("""
        SELECT CASE WHEN f.status='READY' THEN k.duration_ms
                    WHEN f.status='FAILED' AND j.stage='FAILED' AND j.error_code='TINGWU_NO_SPEECH'
                        AND j.silent_duration_ms>0 AND v.fragment_id IS NOT NULL THEN j.silent_duration_ms END
        FROM fragments f
        LEFT JOIN ingestion_jobs j ON j.fragment_id=f.id AND j.user_id=f.user_id
        LEFT JOIN fragment_knowledge k ON k.fragment_id=f.id AND k.user_id=f.user_id
        LEFT JOIN fragment_stored_media v ON v.fragment_id=f.id AND v.user_id=f.user_id AND v.kind='VIDEO'
        WHERE f.user_id=#{user} AND f.id=#{fragment} FOR UPDATE
        """)
    Long lockDuration(@Param("user") long user, @Param("fragment") long fragment);

    @Select(COLUMNS + " AND s.id=#{id}")
    Saved get(@Param("user") long user, @Param("id") long id);

    @Select(COLUMNS + " AND s.fragment_id=#{draft.fragmentId} AND s.start_ms=#{draft.startMs} AND s.end_ms=#{draft.endMs}")
    Saved byRange(@Param("user") long user, @Param("draft") Draft draft);

    @Select("<script>" + COLUMNS + """
        <if test="fragment != null"> AND s.fragment_id=#{fragment} </if>
        <if test="before != null"> AND s.id &lt; #{before} </if>
        <if test="keyword != null"> AND LOCATE(#{keyword}, s.note) > 0 </if>
        ORDER BY s.id DESC LIMIT 51
        </script>
        """)
    List<Saved> page(@Param("user") long user, @Param("fragment") Long fragment,
                     @Param("before") Long before, @Param("keyword") String keyword);

    @Insert("""
        INSERT INTO knowledge_segments(user_id,fragment_id,start_ms,end_ms,note,created_at,updated_at)
        VALUES (#{user},#{draft.fragmentId},#{draft.startMs},#{draft.endMs},#{note},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """)
    void insert(@Param("user") long user, @Param("draft") Draft draft, @Param("note") String note);

    @Insert("""
        INSERT INTO segment_evidence(segment_id,user_id,source_kind,source_ordinal,start_ms,end_ms,excerpt)
        SELECT #{id}, user_id, 'TRANSCRIPT', ordinal, start_ms, end_ms, LEFT(content,1000)
        FROM fragment_sentences WHERE user_id=#{user} AND fragment_id=#{draft.fragmentId}
        AND start_ms < #{draft.endMs} AND end_ms > #{draft.startMs}
        ORDER BY start_ms, ordinal LIMIT 32
        """)
    int snapshot(@Param("user") long user, @Param("id") long id, @Param("draft") Draft draft);

    @Select("""
        SELECT source_kind, source_ordinal, start_ms, end_ms, excerpt FROM segment_evidence
        WHERE user_id=#{user} AND segment_id=#{id} ORDER BY start_ms,source_ordinal
        """)
    List<Evidence> evidence(@Param("user") long user, @Param("id") long id);

    @Insert("""
        INSERT INTO segment_evidence(segment_id,user_id,source_kind,source_ordinal,start_ms,end_ms,excerpt)
        SELECT #{id},user_id,'OCR',at_ms,at_ms,at_ms,LEFT(ocr_text,1000)
        FROM fragment_visual_frames WHERE fragment_id=#{draft.fragmentId} AND user_id=#{user}
          AND ocr_status='OK' AND at_ms>=#{draft.startMs} AND at_ms<#{draft.endMs}
        ORDER BY at_ms LIMIT 60
        """)
    int snapshotFrames(@Param("user") long user, @Param("id") long id, @Param("draft") Draft draft);

    @Update("""
        UPDATE knowledge_segments SET note=#{note},source_origin='USER', revision=revision+1, updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{user} AND id=#{id} AND revision=#{revision}
        """)
    int edit(@Param("user") long user, @Param("id") long id, @Param("revision") long revision, @Param("note") String note);

    @Delete("DELETE FROM knowledge_segments WHERE user_id=#{user} AND id=#{id}")
    int remove(@Param("user") long user, @Param("id") long id);
    @Update("UPDATE knowledge_segments SET source_origin='USER',revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{user} AND id=#{id} AND source_origin='AI_CLAIM'")
    int adopt(@Param("user")long user,@Param("id")long id);
}

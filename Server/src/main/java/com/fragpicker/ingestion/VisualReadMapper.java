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
}

package com.fragpicker.knowledge.search;

import java.time.LocalDate;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ImageSearchMapper {
    record Row(long fragmentId, long atMs, String sha256, byte[] vectorBytes, String title,
               String author, LocalDate businessDate, boolean cover, String excerpt) {
        @Override public String toString() { return "ImageRow[REDACTED]"; }
    }

    @Select("""
        <script>
        SELECT e.fragment_id,e.at_ms,v.sha256,e.vector_bytes,
            LEFT(COALESCE(k.display_title,m.title,'未命名视频'),500) AS title,
            LEFT(m.author_name,100) AS author,f.business_date,
            EXISTS (SELECT 1 FROM fragment_stored_media c WHERE c.user_id=e.user_id
                AND c.fragment_id=e.fragment_id AND c.kind='COVER') AS cover,
            CASE WHEN v.ocr_status='OK' AND CHAR_LENGTH(TRIM(v.ocr_text))>0 THEN LEFT(v.ocr_text,480) ELSE NULL END AS excerpt
        FROM visual_embeddings e
        JOIN fragment_visual_frames v ON v.user_id=e.user_id AND v.fragment_id=e.fragment_id AND v.at_ms=e.at_ms
        JOIN fragments f ON f.id=e.fragment_id AND f.user_id=e.user_id
        JOIN fragment_stored_media s ON s.user_id=e.user_id AND s.fragment_id=e.fragment_id AND s.kind='VIDEO'
        LEFT JOIN fragment_video_metadata m ON m.fragment_id=e.fragment_id AND m.user_id=e.user_id
        LEFT JOIN fragment_knowledge k ON k.fragment_id=e.fragment_id AND k.user_id=e.user_id
        WHERE e.user_id=#{scope.userId} AND e.status='OK' AND e.model_version=#{model}
          AND (e.fragment_id &gt; #{id} OR (e.fragment_id=#{id} AND e.at_ms &gt; #{at}))
        """ + SearchMapper.INTENT_FILTER + SearchMapper.SOURCE_FILTER + """
        <if test="scope.fromDate != null">AND f.business_date &gt;= #{scope.fromDate}</if>
        <if test="scope.toDate != null">AND f.business_date &lt;= #{scope.toDate}</if>
        <if test="scope.author != null">AND LOCATE(#{scope.author},m.author_name)&gt;0</if>
        <if test="scope.category != null">AND JSON_CONTAINS(k.categories,JSON_QUOTE(#{scope.category}))=1</if>
        <if test="scope.keyword != null">AND LOCATE(#{scope.keyword},v.ocr_text)&gt;0</if>
        ORDER BY e.fragment_id,e.at_ms LIMIT #{size}
        </script>
        """)
    @Options(timeout = 5)
    List<Row> page(@Param("scope") SearchScope scope, @Param("model") String model,
                   @Param("id") long id, @Param("at") long at, @Param("size") int size);

    record FrameKey(long fragmentId, long atMs) {}
    record Proof(long fragmentId, long atMs, String frameSha, String vectorSha, String model, String ocrStatus, String excerpt) {
        @Override public String toString() { return "ImageProof[REDACTED]"; }
    }
    @Select("""
        <script>
        SELECT e.fragment_id,e.at_ms,v.sha256 AS frame_sha,SHA2(e.vector_bytes,256) AS vector_sha,
            e.model_version AS model,v.ocr_status,
            CASE WHEN v.ocr_status='OK' AND CHAR_LENGTH(TRIM(v.ocr_text))>0 THEN LEFT(v.ocr_text,480) ELSE NULL END AS excerpt
        FROM visual_embeddings e
        JOIN fragment_visual_frames v ON v.user_id=e.user_id AND v.fragment_id=e.fragment_id AND v.at_ms=e.at_ms
        JOIN fragments f ON f.id=e.fragment_id AND f.user_id=e.user_id
        JOIN fragment_stored_media s ON s.user_id=e.user_id AND s.fragment_id=e.fragment_id AND s.kind='VIDEO'
        LEFT JOIN fragment_video_metadata m ON m.fragment_id=e.fragment_id AND m.user_id=e.user_id
        LEFT JOIN fragment_knowledge k ON k.fragment_id=e.fragment_id AND k.user_id=e.user_id
        WHERE e.user_id=#{scope.userId} AND e.status='OK'
        """ + SearchMapper.INTENT_FILTER + SearchMapper.SOURCE_FILTER + """
        <if test="scope.fromDate != null">AND f.business_date &gt;= #{scope.fromDate}</if>
        <if test="scope.toDate != null">AND f.business_date &lt;= #{scope.toDate}</if>
        <if test="scope.author != null">AND LOCATE(#{scope.author},m.author_name)&gt;0</if>
        <if test="scope.category != null">AND JSON_CONTAINS(k.categories,JSON_QUOTE(#{scope.category}))=1</if>
        <if test="scope.keyword != null">AND LOCATE(#{scope.keyword},v.ocr_text)&gt;0</if>
        AND <foreach collection="keys" item="key" open="(" separator=" OR " close=")">
            (e.fragment_id=#{key.fragmentId} AND e.at_ms=#{key.atMs})
        </foreach>
        ORDER BY e.fragment_id,e.at_ms
        </script>
        """)
    @Options(timeout=5)
    List<Proof> proofs(@Param("scope") SearchScope scope, @Param("keys") List<FrameKey> keys);
}

package com.fragpicker.knowledge.claim;

import java.util.List;
import org.apache.ibatis.annotations.*;

/** Exact source alignment only. Never invent a chunk ordinal or borrow a same-text different source. */
@Mapper
public interface ClaimComparisonReadMapper {
    @Select("""
        SELECT c.ordinal FROM fragment_index_chunks c
        JOIN fragment_indexes i ON i.fragment_id=c.fragment_id AND i.user_id=c.user_id
        JOIN fragments f ON f.id=c.fragment_id AND f.user_id=c.user_id
        WHERE c.user_id=#{owner} AND c.fragment_id=#{video} AND f.status='READY'
          AND i.model_id=#{model} AND i.dimensions=512 AND i.chunker_version IN (#{chunker},#{legacy})
          AND c.source_kind=#{kind} AND c.source_ordinal=#{source}
          AND c.start_ms=#{start} AND COALESCE(c.end_ms,c.start_ms)=#{end}
          AND LOCATE(CONVERT(#{quote} USING utf8mb4) COLLATE utf8mb4_bin,c.content COLLATE utf8mb4_bin)>0
          AND ((#{kind}='TRANSCRIPT' AND EXISTS (
            SELECT 1 FROM fragment_sentences s WHERE s.fragment_id=c.fragment_id AND s.user_id=c.user_id AND s.ordinal=c.source_ordinal
              AND SHA2(s.content,256)=#{sourceHash}
              AND LOCATE(c.content COLLATE utf8mb4_bin,s.content COLLATE utf8mb4_bin)>0))
            OR (#{kind}='OCR' AND EXISTS (
            SELECT 1 FROM fragment_visual_frames v WHERE v.fragment_id=c.fragment_id AND v.user_id=c.user_id AND v.at_ms=c.source_ordinal AND v.ocr_status='OK'
              AND SHA2(v.ocr_text,256)=#{sourceHash}
              AND LOCATE(c.content COLLATE utf8mb4_bin,v.ocr_text COLLATE utf8mb4_bin)>0)))
        ORDER BY c.ordinal LIMIT 3
        """)
    @Options(timeout=5)
    List<Integer> ordinals(@Param("owner")long owner,@Param("video")long video,@Param("kind")String kind,
        @Param("source")long source,@Param("start")long start,@Param("end")long end,@Param("quote")String quote,
        @Param("model")String model,@Param("chunker")String chunker,@Param("legacy")String legacy,@Param("sourceHash")String sourceHash);
}

package com.fragpicker.review;

import com.fragpicker.knowledge.KnowledgeSample;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ReviewDraftSourceMapper {
    record Source(String sourceKind,long sourceOrdinal,long startMs,long endMs,String text,String sourceHash,boolean truncated){
        public KnowledgeSample sample(){return new KnowledgeSample(sourceKind,sourceOrdinal,startMs,endMs,text);}
        @Override public String toString(){return "ReviewDraftSource[REDACTED]";}
    }
    @Select("""
        SELECT * FROM (
            (SELECT 'TRANSCRIPT' AS source_kind,CAST(ordinal AS SIGNED) AS source_ordinal,start_ms,end_ms,
                LEFT(content,500) AS text,SHA2(content,256) AS source_hash,CHAR_LENGTH(content)>500 AS truncated
            FROM fragment_sentences WHERE user_id=#{owner} AND fragment_id=#{video} AND CHAR_LENGTH(TRIM(content))>0
                AND start_ms<#{end} AND (end_ms>#{start} OR (end_ms=start_ms AND start_ms>=#{start}))
            ORDER BY start_ms,ordinal LIMIT 6)
            UNION ALL
            (SELECT 'OCR',p.at_ms,p.at_ms,p.at_ms,LEFT(p.ocr_text,500),SHA2(p.ocr_text,256),CHAR_LENGTH(p.ocr_text)>500
            FROM fragment_visual_frames p JOIN visual_jobs j ON j.fragment_id=p.fragment_id AND j.user_id=p.user_id
            WHERE p.user_id=#{owner} AND p.fragment_id=#{video} AND p.at_ms>=#{start} AND p.at_ms<#{end}
                AND p.ocr_status='OK' AND j.status IN ('READY','PARTIAL') AND CHAR_LENGTH(TRIM(p.ocr_text))>0
            ORDER BY p.at_ms LIMIT 6)
        ) bounded ORDER BY start_ms,source_kind,source_ordinal
        """)
    List<Source> current(@Param("owner")long owner,@Param("video")long video,@Param("start")long start,@Param("end")long end);
}

package com.fragpicker.knowledge.claim;

import com.fragpicker.knowledge.KnowledgeSample;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ClaimMapper {
    record Source(String sourceKind,long sourceOrdinal,long startMs,long endMs,String text,String digest,boolean truncated){
        public KnowledgeSample sample(){return new KnowledgeSample(sourceKind,sourceOrdinal,startMs,endMs,text);}
        @Override public String toString(){return "ClaimSource[REDACTED]";}
    }
    record Row(long id,long userId,long fragmentId,long segmentId,String stableKey,String fieldsJson,String originalJson,String note,
        String sourceKind,long sourceOrdinal,long startMs,long endMs,String evidenceQuote,String evidenceText,String sourceHash,boolean truncated,
        String origin,String extractionModel,String extractionVersion,boolean userModified,boolean reviewed,boolean hidden,long revision,LocalDateTime createdAt,LocalDateTime updatedAt){
        @Override public String toString(){return "ClaimRow[id="+id+"]";}
    }
    record Video(long id,String title,String author,String extractionJson,LocalDateTime extractedAt,Long durationMs){@Override public String toString(){return "ClaimVideo[id="+id+"]";}}
    String FIELDS="id,user_id,fragment_id,segment_id,stable_key,CAST(fields_json AS CHAR) AS fields_json,CAST(original_json AS CHAR) AS original_json,note,source_kind,source_ordinal,start_ms,end_ms,evidence_quote,evidence_text,source_hash,truncated,origin,extraction_model,extraction_version,user_modified,reviewed,hidden,revision,created_at,updated_at";
    @Select("""
        SELECT f.id,COALESCE(k.display_title,LEFT(m.title,200),'未命名视频') AS title,LEFT(m.author_name,100) AS author,
            CAST(k.claim_extraction_json AS CHAR) AS extraction_json,k.claim_extracted_at AS extracted_at,k.duration_ms
        FROM fragments f LEFT JOIN fragment_knowledge k ON k.fragment_id=f.id AND k.user_id=f.user_id
        LEFT JOIN fragment_video_metadata m ON m.fragment_id=f.id AND m.user_id=f.user_id
        WHERE f.id=#{video} AND f.user_id=#{owner}
        """) Video video(@Param("owner")long owner,@Param("video")long video);
    @Select("""
        SELECT 'TRANSCRIPT' AS source_kind,CAST(ordinal AS SIGNED) AS source_ordinal,start_ms,end_ms,CASE WHEN #{quote} IS NULL OR LOCATE(CONVERT(#{quote} USING utf8mb4) COLLATE utf8mb4_bin,LEFT(content,500) COLLATE utf8mb4_bin)>0 THEN LEFT(content,500) ELSE SUBSTRING(content,GREATEST(LOCATE(CONVERT(#{quote} USING utf8mb4) COLLATE utf8mb4_bin,content COLLATE utf8mb4_bin)-LEAST(100,GREATEST(500-CHAR_LENGTH(#{quote}),0)),1),500) END AS text,SHA2(content,256) AS digest,CHAR_LENGTH(content)>500 AS truncated
        FROM fragment_sentences WHERE fragment_id=#{video} AND user_id=#{owner} AND #{kind}='TRANSCRIPT' AND ordinal=#{ordinal}
        UNION ALL
        SELECT 'OCR',p.at_ms,p.at_ms,p.at_ms,CASE WHEN #{quote} IS NULL OR LOCATE(CONVERT(#{quote} USING utf8mb4) COLLATE utf8mb4_bin,LEFT(p.ocr_text,500) COLLATE utf8mb4_bin)>0 THEN LEFT(p.ocr_text,500) ELSE SUBSTRING(p.ocr_text,GREATEST(LOCATE(CONVERT(#{quote} USING utf8mb4) COLLATE utf8mb4_bin,p.ocr_text COLLATE utf8mb4_bin)-LEAST(100,GREATEST(500-CHAR_LENGTH(#{quote}),0)),1),500) END,SHA2(p.ocr_text,256),CHAR_LENGTH(p.ocr_text)>500
        FROM fragment_visual_frames p JOIN visual_jobs v ON v.fragment_id=p.fragment_id AND v.user_id=p.user_id
        WHERE p.fragment_id=#{video} AND p.user_id=#{owner} AND #{kind}='OCR' AND p.at_ms=#{ordinal}
            AND p.ocr_status='OK' AND v.status IN ('READY','PARTIAL')
        """) Source sourceWindow(@Param("owner")long owner,@Param("video")long video,@Param("kind")String kind,@Param("ordinal")long ordinal,@Param("quote")String quote);
    default Source source(long owner,long video,String kind,long ordinal){return sourceWindow(owner,video,kind,ordinal,null);}
    @Select("SELECT "+FIELDS+" FROM knowledge_claims WHERE user_id=#{owner} AND id=#{id}") Row get(@Param("owner")long owner,@Param("id")long id);
    @Select("SELECT "+FIELDS+" FROM knowledge_claims WHERE user_id=#{owner} AND fragment_id=#{video} AND stable_key=#{key}")
    Row byKey(@Param("owner")long owner,@Param("video")long video,@Param("key")String key);
    @Select("<script>SELECT "+FIELDS+" FROM knowledge_claims WHERE user_id=#{owner} AND id>#{after} " + """
        <if test="video != null">AND fragment_id=#{video}</if>
        <if test="!includeHidden">AND hidden=FALSE</if>
        <if test="query != null">AND LOCATE(#{query},JSON_UNQUOTE(JSON_EXTRACT(fields_json,'$.topic')))>0</if>
        ORDER BY id LIMIT #{limit}</script>
        """) List<Row> page(@Param("owner")long owner,@Param("video")Long video,@Param("query")String query,@Param("after")long after,@Param("limit")int limit,@Param("includeHidden")boolean includeHidden);
    @Insert("""
        INSERT INTO knowledge_segments(user_id,fragment_id,start_ms,end_ms,note,source_origin,created_at,updated_at)
        VALUES(#{owner},#{video},#{start},#{end},'',#{origin},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3)) ON DUPLICATE KEY UPDATE id=LAST_INSERT_ID(id)
        """) void segment(@Param("owner")long owner,@Param("video")long video,@Param("start")long start,@Param("end")long end,@Param("origin")String origin);
    @Select("SELECT LAST_INSERT_ID()") long inserted();
    @Insert("""
        INSERT IGNORE INTO segment_evidence(segment_id,user_id,source_kind,source_ordinal,start_ms,end_ms,excerpt)
        VALUES(#{segment},#{owner},#{s.sourceKind},#{s.sourceOrdinal},#{s.startMs},#{s.endMs},#{s.text})
        """) void evidence(@Param("owner")long owner,@Param("segment")long segment,@Param("s")Source source);
    @Insert("""
        INSERT INTO knowledge_claims(user_id,fragment_id,segment_id,stable_key,fields_json,original_json,note,source_kind,source_ordinal,start_ms,end_ms,
            evidence_quote,evidence_text,source_hash,truncated,origin,extraction_model,extraction_version,reviewed,created_at,updated_at)
        VALUES(#{owner},#{video},#{segment},#{key},#{fields},#{fields},#{note},#{s.sourceKind},#{s.sourceOrdinal},#{s.startMs},#{s.endMs},
            #{quote},#{s.text},#{s.digest},#{s.truncated},#{origin},#{model},'EXTRACTIVE_V1',#{reviewed},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """) void insert(@Param("owner")long owner,@Param("video")long video,@Param("segment")long segment,@Param("key")String key,@Param("fields")String fields,
            @Param("note")String note,@Param("quote")String quote,@Param("s")Source source,@Param("origin")String origin,@Param("model")String model,@Param("reviewed")boolean reviewed);
    @Update("""
        UPDATE knowledge_claims SET fields_json=#{fields},note=#{note},reviewed=#{reviewed},hidden=#{hidden},user_modified=TRUE,
            revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{owner} AND id=#{id} AND revision=#{revision}
        """) int edit(@Param("owner")long owner,@Param("id")long id,@Param("revision")long revision,@Param("fields")String fields,@Param("note")String note,@Param("reviewed")boolean reviewed,@Param("hidden")boolean hidden);
    @Update("""
        UPDATE knowledge_claims SET segment_id=#{segment},start_ms=#{s.startMs},end_ms=#{s.endMs},evidence_text=#{s.text},source_hash=#{s.digest},truncated=#{s.truncated},
            reviewed=FALSE,revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{owner} AND id=#{id} AND revision=#{revision}
        """) int revalidate(@Param("owner")long owner,@Param("id")long id,@Param("revision")long revision,@Param("segment")long segment,@Param("s")Source source);
    @Select("SELECT COUNT(*) FROM knowledge_claims WHERE user_id=#{owner} AND segment_id=#{segment}") int segmentClaims(@Param("owner")long owner,@Param("segment")long segment);
    @Select("SELECT COUNT(*) FROM claim_segment_exclusions WHERE user_id=#{owner} AND fragment_id=#{video} AND start_ms=#{start} AND end_ms=#{end}")
    int excluded(@Param("owner")long owner,@Param("video")long video,@Param("start")long start,@Param("end")long end);
    @Insert("INSERT IGNORE INTO claim_segment_exclusions(user_id,fragment_id,start_ms,end_ms,created_at) VALUES(#{owner},#{video},#{start},#{end},UTC_TIMESTAMP(3))")
    void exclude(@Param("owner")long owner,@Param("video")long video,@Param("start")long start,@Param("end")long end);
    @Delete("DELETE FROM claim_segment_exclusions WHERE user_id=#{owner} AND fragment_id=#{video} AND start_ms=#{start} AND end_ms=#{end}")
    void allow(@Param("owner")long owner,@Param("video")long video,@Param("start")long start,@Param("end")long end);
    @Select("SELECT COUNT(*) FROM claim_segment_exclusions WHERE user_id=#{owner} AND fragment_id=#{video}") int exclusions(@Param("owner")long owner,@Param("video")long video);
    @Update("UPDATE fragment_knowledge SET claim_extraction_json=#{json},claim_extracted_at=UTC_TIMESTAMP(3) WHERE user_id=#{owner} AND fragment_id=#{video}")
    int extraction(@Param("owner")long owner,@Param("video")long video,@Param("json")String json);
}

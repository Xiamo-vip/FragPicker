package com.fragpicker.review;

import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ReviewCardMapper {
    record Row(long id,long fragmentId,long segmentId,long startMs,long endMs,String question,String answer,
               long revision,boolean deleted,String creationPayload,LocalDateTime createdAt,LocalDateTime updatedAt,String kind,String contentJson) {
        @Override public String toString(){return "ReviewCardRow[id="+id+"]";}
    }
    record Evidence(String sourceKind,long sourceOrdinal,long startMs,long endMs,String excerpt,boolean truncated,boolean current) {
        @Override public String toString(){return "ReviewEvidence[REDACTED]";}
    }
    String SELECT="""
        SELECT c.id,c.fragment_id,c.segment_id,s.start_ms,s.end_ms,c.question,c.answer,c.revision,c.deleted,
            CAST(c.creation_payload AS CHAR) AS creation_payload,c.created_at,c.updated_at,COALESCE(t.kind,'QUESTION_ANSWER') AS kind,CAST(t.content_json AS CHAR) AS content_json
        FROM review_cards c JOIN knowledge_segments s ON s.id=c.segment_id AND s.user_id=c.user_id AND s.fragment_id=c.fragment_id
        LEFT JOIN review_card_content t ON t.card_id=c.id AND t.user_id=c.user_id
        WHERE c.user_id=#{owner}
        """;
    @Select(SELECT+" AND c.id=#{id}") Row get(@Param("owner")long owner,@Param("id")long id);
    @Select(SELECT+" AND c.request_id=#{request}") Row byRequest(@Param("owner")long owner,@Param("request")String request);
    @Select("<script>"+SELECT+"""
        AND c.deleted=FALSE
        <if test="segment != null">AND c.segment_id=#{segment}</if>
        <if test="before != null">AND c.id &lt; #{before}</if>
        ORDER BY c.id DESC LIMIT #{limit}</script>
        """) List<Row> page(@Param("owner")long owner,@Param("segment")Long segment,@Param("before")Long before,@Param("limit")int limit);
    @Insert("""
        INSERT INTO review_cards(user_id,fragment_id,segment_id,request_id,creation_payload,question,answer,created_at,updated_at)
        VALUES(#{owner},#{video},#{segment},#{request},#{payload},#{question},#{answer},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """) void insert(@Param("owner")long owner,@Param("video")long video,@Param("segment")long segment,
                         @Param("request")String request,@Param("payload")String payload,@Param("question")String question,@Param("answer")String answer);
    @Insert("""
        INSERT INTO review_card_evidence(card_id,user_id,source_kind,source_ordinal,start_ms,end_ms,excerpt,source_hash,truncated)
        SELECT #{id},#{owner},'TRANSCRIPT',ordinal,start_ms,end_ms,LEFT(content,1000),SHA2(content,256),CHAR_LENGTH(content)>1000
        FROM fragment_sentences WHERE user_id=#{owner} AND fragment_id=#{video} AND CHAR_LENGTH(TRIM(content))>0
            AND start_ms<#{end} AND (end_ms>#{start} OR (end_ms=start_ms AND start_ms>=#{start}))
        ORDER BY start_ms,ordinal LIMIT 32
        """) int snapshotTranscript(@Param("owner")long owner,@Param("id")long id,@Param("video")long video,@Param("start")long start,@Param("end")long end);
    @Insert("""
        INSERT INTO review_card_evidence(card_id,user_id,source_kind,source_ordinal,start_ms,end_ms,excerpt,source_hash,truncated)
        SELECT #{id},#{owner},'OCR',p.at_ms,p.at_ms,p.at_ms,LEFT(p.ocr_text,1000),SHA2(p.ocr_text,256),CHAR_LENGTH(p.ocr_text)>1000
        FROM fragment_visual_frames p JOIN visual_jobs j ON j.fragment_id=p.fragment_id AND j.user_id=p.user_id
        WHERE p.user_id=#{owner} AND p.fragment_id=#{video} AND p.at_ms>=#{start} AND p.at_ms<#{end}
            AND p.ocr_status='OK' AND j.status IN ('READY','PARTIAL') AND CHAR_LENGTH(TRIM(p.ocr_text))>0
        ORDER BY p.at_ms LIMIT 60
        """) int snapshotOcr(@Param("owner")long owner,@Param("id")long id,@Param("video")long video,@Param("start")long start,@Param("end")long end);
    @Select("""
        SELECT e.source_kind,e.source_ordinal,e.start_ms,e.end_ms,e.excerpt,e.truncated,
            CASE WHEN e.source_kind='TRANSCRIPT' THEN
                t.ordinal IS NOT NULL AND t.start_ms=e.start_ms AND t.end_ms=e.end_ms AND SHA2(t.content,256)=e.source_hash
            ELSE p.at_ms IS NOT NULL AND p.ocr_status='OK' AND j.status IN ('READY','PARTIAL')
                AND p.at_ms=e.start_ms AND p.at_ms=e.end_ms AND SHA2(p.ocr_text,256)=e.source_hash END AS current
        FROM review_card_evidence e JOIN review_cards c ON c.id=e.card_id AND c.user_id=e.user_id AND c.deleted=FALSE
        LEFT JOIN fragment_sentences t ON e.source_kind='TRANSCRIPT' AND t.fragment_id=c.fragment_id AND t.user_id=c.user_id AND t.ordinal=e.source_ordinal
        LEFT JOIN fragment_visual_frames p ON e.source_kind='OCR' AND p.fragment_id=c.fragment_id AND p.user_id=c.user_id AND p.at_ms=e.source_ordinal
        LEFT JOIN visual_jobs j ON j.fragment_id=p.fragment_id AND j.user_id=p.user_id
        WHERE e.user_id=#{owner} AND e.card_id=#{id} ORDER BY e.start_ms,e.source_kind,e.source_ordinal
        """) List<Evidence> evidence(@Param("owner")long owner,@Param("id")long id);
    @Update("""
        UPDATE review_cards SET question=#{question},answer=#{answer},revision=revision+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{owner} AND id=#{id} AND revision=#{revision} AND deleted=FALSE
        """) int edit(@Param("owner")long owner,@Param("id")long id,@Param("revision")long revision,@Param("question")String question,@Param("answer")String answer);
    @Update("""
        UPDATE review_cards SET deleted=TRUE,creation_payload=NULL,question='',answer='',revision=revision+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{owner} AND id=#{id} AND revision=#{revision} AND deleted=FALSE
        """) int remove(@Param("owner")long owner,@Param("id")long id,@Param("revision")long revision);
    @Delete("DELETE FROM review_card_evidence WHERE user_id=#{owner} AND card_id=#{id}") int removeEvidence(@Param("owner")long owner,@Param("id")long id);
}

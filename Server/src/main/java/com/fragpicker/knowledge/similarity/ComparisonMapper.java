package com.fragpicker.knowledge.similarity;

import com.fragpicker.knowledge.similarity.ContentComparison.*;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ComparisonMapper {
    @Select("SELECT id FROM fragments WHERE user_id=#{owner} AND id=#{id} FOR UPDATE")
    @Options(timeout = 4)
    Long lock(@Param("owner") long owner, @Param("id") long id);

    // Sample across the timeline rather than truncating the end. Join payloads only after sampling.
    @Select("""
        WITH positions AS (
            SELECT at_ms,ROW_NUMBER() OVER (ORDER BY at_ms) AS rn,COUNT(*) OVER () AS total
            FROM fragment_visual_frames WHERE user_id=#{owner} AND fragment_id=#{id}
        )
        SELECT p.at_ms,v.dhash,p.total FROM positions p
        JOIN fragment_visual_frames v ON v.user_id=#{owner} AND v.fragment_id=#{id} AND v.at_ms=p.at_ms
        WHERE p.total<=120 OR MOD((p.rn-1)*119,NULLIF(p.total-1,0))<119
        ORDER BY p.at_ms
        """)
    @Options(timeout = 4)
    List<Frame> frames(@Param("owner") long owner, @Param("id") long id);

    @Select("""
        WITH positions AS (
            SELECT ordinal,ROW_NUMBER() OVER (ORDER BY ordinal) AS rn,COUNT(*) OVER () AS total
            FROM fragment_sentences WHERE user_id=#{owner} AND fragment_id=#{id}
        )
        SELECT s.start_ms,s.end_ms,LEFT(s.content,512) AS content,p.total,CHAR_LENGTH(s.content)>512 AS shortened
        FROM positions p JOIN fragment_sentences s ON s.user_id=#{owner} AND s.fragment_id=#{id} AND s.ordinal=p.ordinal
        WHERE p.total<=256 OR MOD((p.rn-1)*255,NULLIF(p.total-1,0))<255
        ORDER BY p.ordinal
        """)
    @Options(timeout = 4)
    List<Sentence> sentences(@Param("owner") long owner, @Param("id") long id);

    @Select("""
        WITH positions AS (
            SELECT c.ordinal,ROW_NUMBER() OVER (ORDER BY c.start_ms,c.ordinal) AS rn,COUNT(*) OVER () AS total
            FROM fragment_index_chunks c JOIN fragment_indexes i ON i.fragment_id=c.fragment_id AND i.user_id=c.user_id
            WHERE c.user_id=#{owner} AND c.fragment_id=#{id} AND i.model_id=#{model}
                AND i.chunker_version IN (#{current},#{legacy})
                AND c.source_kind IN ('OCR','TRANSCRIPT') AND c.start_ms IS NOT NULL
        )
        SELECT c.ordinal,c.source_kind AS kind,c.start_ms,c.end_ms,c.content,c.embedding,p.total
        FROM positions p JOIN fragment_index_chunks c ON c.user_id=#{owner} AND c.fragment_id=#{id} AND c.ordinal=p.ordinal
        WHERE p.total<=128 OR MOD((p.rn-1)*127,NULLIF(p.total-1,0))<127
        ORDER BY p.rn
        """)
    @Options(timeout = 4)
    List<Chunk> chunks(@Param("owner") long owner, @Param("id") long id, @Param("model") String model,
                       @Param("current") String current, @Param("legacy") String legacy);

    @Delete("DELETE FROM fragment_similarities WHERE user_id=#{owner} AND lower_id=#{lo} AND higher_id=#{hi}")
    void clear(@Param("owner") long owner, @Param("lo") long lo, @Param("hi") long hi);

    @Insert("""
        INSERT INTO fragment_similarities(user_id,lower_id,higher_id,algorithm_version,input_digest,
            same_file,same_platform_resource,frame_score,transcript_score,knowledge_score,evidence,analyzed_at)
        VALUES(#{owner},#{lo},#{hi},#{r.version},#{digest},#{r.sameFile},#{r.samePlatformResource},
            #{r.frameScore},#{r.transcriptScore},#{r.knowledgeScore},#{evidence},UTC_TIMESTAMP(3))
        ON DUPLICATE KEY UPDATE
            analyzed_at=IF(input_digest=#{digest} AND algorithm_version=#{r.version},analyzed_at,UTC_TIMESTAMP(3)),
            algorithm_version=#{r.version},input_digest=#{digest},same_file=#{r.sameFile},
            same_platform_resource=#{r.samePlatformResource},frame_score=#{r.frameScore},
            transcript_score=#{r.transcriptScore},knowledge_score=#{r.knowledgeScore},evidence=#{evidence}
        """)
    void save(@Param("owner") long owner, @Param("lo") long lo, @Param("hi") long hi,
              @Param("r") ContentComparison.Result result, @Param("digest") byte[] digest, @Param("evidence") String evidence);
}

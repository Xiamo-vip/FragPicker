package com.fragpicker.knowledge;

import com.fragpicker.ingestion.IngestionJob;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface EnrichmentMapper {
    @Select("""
            SELECT * FROM ingestion_jobs WHERE (stage = 'KNOWLEDGE_PENDING' AND next_attempt_at <= UTC_TIMESTAMP(3))
                OR (stage = 'KNOWLEDGE_ENRICHING' AND lease_expires_at <= UTC_TIMESTAMP(3))
            ORDER BY next_attempt_at, id LIMIT 1 FOR UPDATE SKIP LOCKED
            """)
    IngestionJob lockNext();
    @Update("""
            UPDATE ingestion_jobs SET stage = 'KNOWLEDGE_ENRICHING', attempt_count = attempt_count + 1,
                knowledge_attempt_count = knowledge_attempt_count + 1, version = version + 1,
                lease_owner = #{owner}, lease_expires_at = TIMESTAMPADD(SECOND, #{seconds}, UTC_TIMESTAMP(3)), error_code = NULL WHERE id = #{id}
            """)
    int claim(@Param("id") long id, @Param("owner") String owner, @Param("seconds") long seconds);
    @Select("""
            SELECT id FROM ingestion_jobs WHERE id = #{jobId} AND user_id = #{userId} AND fragment_id = #{fragmentId}
                AND stage = 'KNOWLEDGE_ENRICHING' AND version = #{version} AND lease_owner = #{owner}
                AND lease_expires_at > UTC_TIMESTAMP(3) FOR UPDATE
            """)
    Long lockValid(EnrichmentLease lease);
    @Update("""
            UPDATE ingestion_jobs SET stage = #{stage}, error_code = #{error}, version = version + 1,
                lease_owner = NULL, lease_expires_at = NULL, next_attempt_at = TIMESTAMPADD(SECOND, #{delay}, UTC_TIMESTAMP(3)) WHERE id = #{id}
            """)
    int finish(@Param("id") long id, @Param("stage") String stage, @Param("error") String error, @Param("delay") long delay);
    @Update("""
        UPDATE ingestion_jobs SET stage='KNOWLEDGE_PENDING',error_code=#{error},next_attempt_at=#{due},version=version+1,
        lease_owner=NULL,lease_expires_at=NULL,knowledge_attempt_count=GREATEST(knowledge_attempt_count-1,0),attempt_count=GREATEST(attempt_count-1,0)
        WHERE id=#{id}
        """)
    int defer(@Param("id")long id,@Param("error")String error,@Param("due")java.time.LocalDateTime due);
    @Select("""
            SELECT m.title, m.author_name AS author, f.note, k.summary, CAST(k.keywords AS CHAR) AS keywords
            FROM fragment_knowledge k JOIN fragments f ON f.id = k.fragment_id AND f.user_id = k.user_id
            LEFT JOIN fragment_video_metadata m ON m.fragment_id = k.fragment_id AND m.user_id = k.user_id
            WHERE k.fragment_id = #{fragmentId} AND k.user_id = #{userId}
            """)
    KnowledgeSource source(EnrichmentLease lease);
    // Rank coordinates only: the wire payload is bounded to eight 500-character samples.
    // Each present modality gets four slots, and unused capacity goes to the other modality.
    @Select("""
        WITH coordinates AS (
            SELECT 'TRANSCRIPT' AS kind, CAST(ordinal AS SIGNED) AS source_ordinal, start_ms, end_ms
            FROM fragment_sentences WHERE fragment_id=#{fragmentId} AND user_id=#{userId}
                AND content REGEXP '[[:alnum:]]'
            UNION ALL
            SELECT 'OCR', p.at_ms, p.at_ms, p.at_ms FROM fragment_visual_frames p
            JOIN visual_jobs v ON v.fragment_id=p.fragment_id AND v.user_id=p.user_id
            WHERE p.fragment_id=#{fragmentId} AND p.user_id=#{userId} AND p.ocr_status='OK'
                AND v.status IN ('READY','PARTIAL') AND p.ocr_text REGEXP '[[:alnum:]]'
        ), ranked AS (
            SELECT kind, source_ordinal, start_ms, end_ms,
                ROW_NUMBER() OVER (PARTITION BY kind ORDER BY start_ms,source_ordinal)-1 AS rn,
                CAST(COUNT(*) OVER (PARTITION BY kind) AS SIGNED) AS n,
                CAST(COUNT(*) OVER () AS SIGNED) AS total FROM coordinates
        ), budgeted AS (
            SELECT *, LEAST(n,GREATEST(4,8-(total-n))) AS slots FROM ranked
        ), positions AS (
            SELECT 0 AS slot UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3
            UNION ALL SELECT 4 UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7
        ), selected AS (
            SELECT DISTINCT b.kind,b.source_ordinal,b.start_ms,b.end_ms FROM budgeted b JOIN positions i
                ON i.slot < b.slots AND b.rn=FLOOR(i.slot*(b.n-1)/GREATEST(b.slots-1,1))
        )
        SELECT c.kind AS source_kind,c.source_ordinal,c.start_ms,c.end_ms,
            LEFT(CASE WHEN c.kind='TRANSCRIPT' THEN s.content ELSE p.ocr_text END,500) AS text
        FROM selected c LEFT JOIN fragment_sentences s ON c.kind='TRANSCRIPT'
            AND s.fragment_id=#{fragmentId} AND s.user_id=#{userId} AND s.ordinal=c.source_ordinal
        LEFT JOIN fragment_visual_frames p ON c.kind='OCR'
            AND p.fragment_id=#{fragmentId} AND p.user_id=#{userId} AND p.at_ms=c.source_ordinal
        ORDER BY c.start_ms,c.kind,c.source_ordinal LIMIT 8
        """)
    List<KnowledgeSample> evidence(EnrichmentLease lease);

    @Select("""
        SELECT 'TRANSCRIPT' AS source_kind,CAST(ordinal AS SIGNED) AS source_ordinal,start_ms,end_ms,LEFT(content,500) AS text
        FROM fragment_sentences WHERE fragment_id=#{lease.fragmentId} AND user_id=#{lease.userId}
            AND #{kind}='TRANSCRIPT' AND ordinal=#{ordinal}
        UNION ALL
        SELECT 'OCR',p.at_ms,p.at_ms,p.at_ms,LEFT(p.ocr_text,500) FROM fragment_visual_frames p
        JOIN visual_jobs v ON v.fragment_id=p.fragment_id AND v.user_id=p.user_id
        WHERE p.fragment_id=#{lease.fragmentId} AND p.user_id=#{lease.userId} AND #{kind}='OCR'
            AND p.at_ms=#{ordinal} AND p.ocr_status='OK' AND v.status IN ('READY','PARTIAL')
        """)
    KnowledgeSample original(@Param("lease") EnrichmentLease lease,@Param("kind") String kind,@Param("ordinal") long ordinal);
    @Update("""
            UPDATE fragment_knowledge SET enriched_summary = #{result.summary}, bullet_points = #{points}, categories = #{categories},
                display_title = #{result.displayTitle}, introduction = #{result.introduction},
                concept_candidates = #{concepts}, enrichment_model = #{model}, enriched_at = UTC_TIMESTAMP(3) WHERE fragment_id = #{lease.fragmentId} AND user_id = #{lease.userId}
            """)
    int save(@Param("lease") EnrichmentLease lease, @Param("result") EnrichmentResult result, @Param("points") String points,
             @Param("categories") String categories, @Param("model") String model, @Param("concepts") String concepts);
}

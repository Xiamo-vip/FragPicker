package com.fragpicker.knowledge.graph;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface GraphMapper {
    String DOMAIN = """
        AND (#{domain} IS NULL OR EXISTS(SELECT 1 FROM fragment_knowledge kd
            WHERE kd.user_id=f.user_id AND kd.fragment_id=f.id AND JSON_CONTAINS(kd.categories,JSON_QUOTE(#{domain}))))
        """;

    record Node(long id, String name, String kind, long segments) {}
    record Edge(long sourceId, long targetId, String kind, long evidenceCount, long originalSourceId, long originalTargetId, String originalKind, long revision) {}
    record Evidence(long fragmentId, int ordinal, String sourceKind, long startMs, long endMs, String text) {
        @Override public String toString() { return "GraphEvidence[redacted]"; }
    }
    record Mention(long fragmentId,int ordinal,String title,String sourceKind,long startMs,long endMs,String text,String origin) {
        @Override public String toString(){return "ConceptMention[redacted]";}
    }
    @Select("""
        SELECT s.fragment_id,c.ordinal,COALESCE(NULLIF(k.display_title,''),m.title,'未命名视频') AS title,
            c.source_kind,c.start_ms,c.end_ms,c.content AS text,s.origin
        FROM segment_concepts s
        JOIN fragment_index_chunks c ON c.user_id=s.user_id AND c.fragment_id=s.fragment_id AND c.ordinal=s.chunk_ordinal
        JOIN fragments f ON f.user_id=s.user_id AND f.id=s.fragment_id AND f.status='READY'
        LEFT JOIN fragment_knowledge k ON k.user_id=s.user_id AND k.fragment_id=s.fragment_id
        LEFT JOIN fragment_video_metadata m ON m.user_id=s.user_id AND m.fragment_id=s.fragment_id
        WHERE s.user_id=#{owner} AND s.concept_id=#{id}
          AND (c.source_kind='TRANSCRIPT' OR c.source_kind='OCR')
          AND (s.fragment_id>#{afterFragment} OR (s.fragment_id=#{afterFragment} AND s.chunk_ordinal>#{afterOrdinal}))
        """ + DOMAIN + """
        ORDER BY s.fragment_id,s.chunk_ordinal LIMIT #{limit}
        """)
    @Options(timeout=3)
    List<Mention> mentions(@Param("owner") long owner,@Param("id") long id,@Param("afterFragment") long afterFragment,
        @Param("afterOrdinal") int afterOrdinal,@Param("limit") int limit,@Param("domain") String domain);

    String EFFECTIVE = """
        SELECT r.*,
          CASE WHEN COALESCE(p.corrected_kind,r.relation_kind) IN ('RELATED_TO','CONTRASTS') THEN LEAST(r.source_id,r.target_id)
               WHEN COALESCE(p.reversed,0)=1 THEN r.target_id ELSE r.source_id END AS effective_source,
          CASE WHEN COALESCE(p.corrected_kind,r.relation_kind) IN ('RELATED_TO','CONTRASTS') THEN GREATEST(r.source_id,r.target_id)
               WHEN COALESCE(p.reversed,0)=1 THEN r.source_id ELSE r.target_id END AS effective_target,
          COALESCE(p.corrected_kind,r.relation_kind) AS effective_kind,COALESCE(p.revision,0) AS revision
        FROM concept_relations r LEFT JOIN concept_relation_preferences p ON p.user_id=r.user_id
          AND p.source_id=r.source_id AND p.target_id=r.target_id AND p.original_kind=r.relation_kind
        WHERE r.user_id=#{owner} AND COALESCE(p.hidden,0)=0
        """;

    String LIVE = """
        JOIN fragment_indexes i ON i.fragment_id=s.fragment_id AND i.user_id=s.user_id
        JOIN fragments f ON f.id=i.fragment_id AND f.user_id=i.user_id AND f.status='READY'
        """;

    @Select("""
        SELECT c.id,c.display_name AS name,c.kind,
        (SELECT COUNT(*) FROM segment_concepts s
        """ + LIVE + """
        WHERE s.user_id=c.user_id AND s.concept_id=c.id
        """ + DOMAIN + """
        ) AS segments
        FROM knowledge_concepts c WHERE c.user_id=#{owner} AND c.id=#{id}
        """)
    @Options(timeout=3)
    Node node(@Param("owner") long owner,@Param("id") long id,@Param("domain") String domain);

    @Select("""
        SELECT c.id,c.display_name AS name,c.kind,COUNT(*) AS segments
        FROM knowledge_concepts c JOIN segment_concepts s ON s.user_id=c.user_id AND s.concept_id=c.id
        """ + LIVE + """
        WHERE c.user_id=#{owner} AND c.id>#{after}
        AND (#{query}='' OR EXISTS(SELECT 1 FROM concept_aliases a
            WHERE a.user_id=c.user_id AND a.concept_id=c.id AND LOCATE(#{query},a.name_key)>0))
        """ + DOMAIN + """
        GROUP BY c.id,c.display_name,c.kind ORDER BY c.id LIMIT #{limit}
        """)
    @Options(timeout=3)
    List<Node> nodes(@Param("owner") long owner,@Param("query") String query,@Param("after") long after,@Param("limit") int limit,@Param("domain") String domain);

    @Select("""
        SELECT r.effective_source AS source_id,r.effective_target AS target_id,r.effective_kind AS kind,COUNT(*) AS evidence_count,
        r.source_id AS original_source_id,r.target_id AS original_target_id,r.relation_kind AS original_kind,r.revision
        FROM (
        """ + EFFECTIVE + """
        ) r
        JOIN fragments f ON f.id=r.fragment_id AND f.user_id=r.user_id AND f.status='READY'
        WHERE r.user_id=#{owner} AND (r.source_id=#{id} OR r.target_id=#{id})
        """ + DOMAIN + """
        GROUP BY r.source_id,r.target_id,r.relation_kind,r.effective_source,r.effective_target,r.effective_kind,r.revision
        ORDER BY evidence_count DESC,r.source_id,r.target_id,r.relation_kind LIMIT #{limit}
        """)
    @Options(timeout=3)
    List<Edge> edges(@Param("owner") long owner,@Param("id") long id,@Param("limit") int limit,@Param("domain") String domain);

    @Select("""
        SELECT r.fragment_id,c.ordinal,c.source_kind,c.start_ms,c.end_ms,c.content AS text
        FROM (
        """ + EFFECTIVE + """
        ) r
        JOIN fragment_index_chunks c ON c.fragment_id=r.fragment_id AND c.user_id=r.user_id AND c.ordinal=r.chunk_ordinal
        JOIN fragments f ON f.id=c.fragment_id AND f.user_id=c.user_id AND f.status='READY'
        WHERE r.user_id=#{owner} AND r.effective_source=#{source} AND r.effective_target=#{target} AND r.effective_kind=#{kind}
        AND (c.source_kind='TRANSCRIPT' OR c.source_kind='OCR')
        """ + DOMAIN + """
        ORDER BY r.fragment_id,c.ordinal LIMIT #{limit}
        """)
    @Options(timeout=3)
    List<Evidence> evidence(@Param("owner") long owner,@Param("source") long source,@Param("target") long target,
                           @Param("kind") String kind,@Param("limit") int limit,@Param("domain") String domain);
}

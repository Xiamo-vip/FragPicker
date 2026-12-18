package com.fragpicker.knowledge.graph;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface GraphMapper {
    record Node(long id, String name, String kind, long segments) {}
    record Edge(long sourceId, long targetId, String kind, long evidenceCount) {}
    record Evidence(long fragmentId, int ordinal, String sourceKind, long startMs, long endMs, String text) {
        @Override public String toString() { return "GraphEvidence[redacted]"; }
    }
    String LIVE = """
        JOIN fragment_indexes i ON i.fragment_id=s.fragment_id AND i.user_id=s.user_id
        JOIN fragments f ON f.id=i.fragment_id AND f.user_id=i.user_id AND f.status='READY'
        """;

    @Select("""
        SELECT c.id,c.display_name AS name,c.kind,
        (SELECT COUNT(*) FROM segment_concepts s
        """ + LIVE + """
        WHERE s.user_id=c.user_id AND s.concept_id=c.id) AS segments
        FROM knowledge_concepts c WHERE c.user_id=#{owner} AND c.id=#{id}
        """)
    @Options(timeout=3)
    Node node(@Param("owner") long owner,@Param("id") long id);

    @Select("""
        SELECT c.id,c.display_name AS name,c.kind,COUNT(*) AS segments
        FROM knowledge_concepts c JOIN segment_concepts s ON s.user_id=c.user_id AND s.concept_id=c.id
        """ + LIVE + """
        WHERE c.user_id=#{owner} AND c.id>#{after}
        AND (#{query}='' OR EXISTS(SELECT 1 FROM concept_aliases a
            WHERE a.user_id=c.user_id AND a.concept_id=c.id AND LOCATE(#{query},a.name_key)>0))
        GROUP BY c.id,c.display_name,c.kind ORDER BY c.id LIMIT #{limit}
        """)
    @Options(timeout=3)
    List<Node> nodes(@Param("owner") long owner,@Param("query") String query,@Param("after") long after,@Param("limit") int limit);

    @Select("""
        SELECT r.source_id,r.target_id,r.relation_kind AS kind,COUNT(*) AS evidence_count
        FROM concept_relations r
        JOIN fragments f ON f.id=r.fragment_id AND f.user_id=r.user_id AND f.status='READY'
        WHERE r.user_id=#{owner} AND (r.source_id=#{id} OR r.target_id=#{id})
        GROUP BY r.source_id,r.target_id,r.relation_kind
        ORDER BY evidence_count DESC,r.source_id,r.target_id,r.relation_kind LIMIT #{limit}
        """)
    @Options(timeout=3)
    List<Edge> edges(@Param("owner") long owner,@Param("id") long id,@Param("limit") int limit);

    @Select("""
        SELECT r.fragment_id,c.ordinal,c.source_kind,c.start_ms,c.end_ms,c.content AS text
        FROM concept_relations r
        JOIN fragment_index_chunks c ON c.fragment_id=r.fragment_id AND c.user_id=r.user_id AND c.ordinal=r.chunk_ordinal
        JOIN fragments f ON f.id=c.fragment_id AND f.user_id=c.user_id AND f.status='READY'
        WHERE r.user_id=#{owner} AND r.source_id=#{source} AND r.target_id=#{target} AND r.relation_kind=#{kind}
        AND (c.source_kind='TRANSCRIPT' OR c.source_kind='OCR')
        ORDER BY r.fragment_id,c.ordinal LIMIT #{limit}
        """)
    @Options(timeout=3)
    List<Evidence> evidence(@Param("owner") long owner,@Param("source") long source,@Param("target") long target,
                           @Param("kind") String kind,@Param("limit") int limit);
}

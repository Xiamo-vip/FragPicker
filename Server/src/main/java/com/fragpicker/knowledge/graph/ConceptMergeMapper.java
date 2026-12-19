package com.fragpicker.knowledge.graph;

import org.apache.ibatis.annotations.*;

@Mapper
public interface ConceptMergeMapper {
    record Choice(long sourceId,long targetId,String kind,boolean hidden,String correctedKind,boolean reversed,long revision) {}
    @Select("""
        SELECT source_id,target_id,original_kind AS kind,hidden,corrected_kind,reversed,revision
        FROM concept_relation_preferences WHERE user_id=#{owner} AND (source_id=#{source} OR target_id=#{source})
        ORDER BY source_id,target_id,original_kind LIMIT 1001
        """)
    java.util.List<Choice> preferences(@Param("owner") long owner,@Param("source") long source);

    @Insert("""
        INSERT INTO segment_concepts(user_id,fragment_id,chunk_ordinal,concept_id,origin,created_at)
        SELECT old.user_id,old.fragment_id,old.chunk_ordinal,#{target},old.origin,old.created_at FROM segment_concepts old
        WHERE old.user_id=#{owner} AND old.concept_id=#{source}
        ON DUPLICATE KEY UPDATE origin=IF(segment_concepts.origin='USER','USER',VALUES(origin))
        """)
    void links(@Param("owner") long owner,@Param("source") long source,@Param("target") long target);

    // Copy before deleting either old endpoint. Symmetric relations keep canonical ordering.
    @Insert("""
        INSERT INTO concept_relations(user_id,source_id,target_id,relation_kind,fragment_id,chunk_ordinal,origin,created_at)
        SELECT user_id,
            CASE WHEN relation_kind IN ('RELATED_TO','CONTRASTS') THEN LEAST(a,b) ELSE a END,
            CASE WHEN relation_kind IN ('RELATED_TO','CONTRASTS') THEN GREATEST(a,b) ELSE b END,
            relation_kind,fragment_id,chunk_ordinal,origin,created_at
        FROM (
            SELECT user_id,IF(source_id=#{source},#{target},source_id) AS a,
                IF(target_id=#{source},#{target},target_id) AS b,
                relation_kind,fragment_id,chunk_ordinal,origin,created_at
            FROM concept_relations
            WHERE user_id=#{owner} AND (source_id=#{source} OR target_id=#{source})
        ) moved WHERE a<>b
        ON DUPLICATE KEY UPDATE origin=IF(concept_relations.origin='USER','USER',VALUES(origin))
        """)
    void relations(@Param("owner") long owner,@Param("source") long source,@Param("target") long target);

    @Update("UPDATE concept_aliases SET concept_id=#{target} WHERE user_id=#{owner} AND concept_id=#{source}")
    void aliases(@Param("owner") long owner,@Param("source") long source,@Param("target") long target);

    @Delete("DELETE FROM knowledge_concepts WHERE user_id=#{owner} AND id=#{source}")
    int remove(@Param("owner") long owner,@Param("source") long source);
}

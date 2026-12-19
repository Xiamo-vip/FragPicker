package com.fragpicker.knowledge.graph;

import org.apache.ibatis.annotations.*;

@Mapper
public interface RelationPreferenceMapper {
    record Hidden(long originalSourceId,long originalTargetId,String originalKind,long revision,String sourceName,String targetName) {}
    @Select("""
        SELECT p.source_id AS original_source_id,p.target_id AS original_target_id,p.original_kind,p.revision,
            a.display_name AS source_name,b.display_name AS target_name
        FROM concept_relation_preferences p
        JOIN knowledge_concepts a ON a.user_id=p.user_id AND a.id=p.source_id
        JOIN knowledge_concepts b ON b.user_id=p.user_id AND b.id=p.target_id
        WHERE p.user_id=#{owner} AND p.hidden=1 AND (p.source_id=#{focus} OR p.target_id=#{focus})
        AND (p.source_id>#{afterSource} OR (p.source_id=#{afterSource} AND p.target_id>#{afterTarget})
            OR (p.source_id=#{afterSource} AND p.target_id=#{afterTarget} AND p.original_kind>#{afterKind}))
        ORDER BY p.source_id,p.target_id,p.original_kind LIMIT #{limit}
        """)
    @Options(timeout=3)
    java.util.List<Hidden> hidden(@Param("owner") long owner,@Param("focus") long focus,@Param("afterSource") long afterSource,
        @Param("afterTarget") long afterTarget,@Param("afterKind") String afterKind,@Param("limit") int limit);

    record Preference(boolean hidden,String correctedKind,boolean reversed,long revision) {}
    @Select("""
        SELECT hidden,corrected_kind,reversed,revision FROM concept_relation_preferences
        WHERE user_id=#{owner} AND source_id=#{source} AND target_id=#{target} AND original_kind=#{kind}
        """)
    Preference get(@Param("owner") long owner,@Param("source") long source,@Param("target") long target,@Param("kind") String kind);
    @Select("""
        SELECT COUNT(*) FROM concept_relations WHERE user_id=#{owner} AND source_id=#{source}
        AND target_id=#{target} AND relation_kind=#{kind}
        """)
    long evidence(@Param("owner") long owner,@Param("source") long source,@Param("target") long target,@Param("kind") String kind);
    @Insert("""
        INSERT INTO concept_relation_preferences(user_id,source_id,target_id,original_kind,hidden,corrected_kind,reversed,revision,updated_at)
        VALUES(#{owner},#{source},#{target},#{kind},#{value.hidden},#{value.correctedKind},#{value.reversed},#{value.revision},UTC_TIMESTAMP(3))
        ON DUPLICATE KEY UPDATE hidden=VALUES(hidden),corrected_kind=VALUES(corrected_kind),
        reversed=VALUES(reversed),revision=VALUES(revision),updated_at=VALUES(updated_at)
        """)
    void save(@Param("owner") long owner,@Param("source") long source,@Param("target") long target,
              @Param("kind") String kind,@Param("value") Preference value);
}

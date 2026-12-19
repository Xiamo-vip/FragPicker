package com.fragpicker.knowledge.graph;

import org.apache.ibatis.annotations.*;

@Mapper
public interface RelationPreferenceMapper {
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

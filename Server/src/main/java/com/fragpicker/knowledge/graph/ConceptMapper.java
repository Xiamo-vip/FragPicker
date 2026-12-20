package com.fragpicker.knowledge.graph;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ConceptMapper {
    record Link(long id, String origin) {}
    record Edge(long left, long right) {}

    @Select("SELECT keywords FROM fragment_knowledge WHERE user_id=#{owner} AND fragment_id=#{video}")
    String keywords(@Param("owner") long owner, @Param("video") long video);

    @Select("SELECT concept_candidates FROM fragment_knowledge WHERE user_id=#{owner} AND fragment_id=#{video}")
    String candidates(@Param("owner") long owner, @Param("video") long video);

    @Select("SELECT DISTINCT concept_id FROM segment_concepts WHERE user_id=#{owner} AND fragment_id=#{video}")
    List<Long> attached(@Param("owner") long owner, @Param("video") long video);

    @Select("SELECT concept_id FROM concept_aliases WHERE user_id=#{owner} AND name_key=#{key}")
    Long resolve(@Param("owner") long owner, @Param("key") String key);

    @Insert("INSERT INTO knowledge_concepts(user_id,display_name,kind) VALUES(#{owner},#{name},#{kind})")
    void create(@Param("owner") long owner, @Param("name") String name, @Param("kind") String kind);

    @Insert("INSERT INTO concept_aliases(user_id,name_key,concept_id) VALUES(#{owner},#{key},LAST_INSERT_ID())")
    void aliasCreated(@Param("owner") long owner, @Param("key") String key);

    @Insert("""
        <script>
        INSERT INTO segment_concepts(user_id,fragment_id,chunk_ordinal,concept_id,origin) VALUES
        <foreach collection="links" item="link" separator=",">
        (#{owner},#{video},#{ordinal},#{link.id},#{link.origin})
        </foreach>
        </script>
        """)
    void attach(@Param("owner") long owner, @Param("video") long video, @Param("ordinal") int ordinal,
                @Param("links") List<Link> links);

    @Insert("""
        <script>
        INSERT INTO concept_relations(user_id,source_id,target_id,relation_kind,fragment_id,chunk_ordinal,origin) VALUES
        <foreach collection="edges" item="edge" separator=",">
        (#{owner},#{edge.left},#{edge.right},'RELATED_TO',#{video},#{ordinal},'LOCAL')
        </foreach>
        </script>
        """)
    void relate(@Param("owner") long owner, @Param("video") long video, @Param("ordinal") int ordinal,
                @Param("edges") List<Edge> edges);

    @Delete("""
        <script>
        DELETE c FROM knowledge_concepts c
        LEFT JOIN segment_concepts s ON s.user_id=c.user_id AND s.concept_id=c.id
        WHERE c.user_id=#{owner} AND s.concept_id IS NULL AND c.id IN
        <foreach collection="ids" item="id" open="(" close=")" separator=",">#{id}</foreach>
        </script>
        """)
    void prune(@Param("owner") long owner, @Param("ids") List<Long> ids);
}

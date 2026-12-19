package com.fragpicker.knowledge.graph;

import org.apache.ibatis.annotations.*;

@Mapper
public interface ConceptEditMapper {
    record Node(long id,String name,String kind) {}
    @Select("SELECT id,display_name AS name,kind FROM knowledge_concepts WHERE user_id=#{owner} AND id=#{id}")
    Node get(@Param("owner") long owner,@Param("id") long id);
    @Select("SELECT concept_id FROM concept_aliases WHERE user_id=#{owner} AND name_key=#{key}")
    Long resolve(@Param("owner") long owner,@Param("key") String key);
    @Insert("INSERT INTO concept_aliases(user_id,name_key,concept_id) VALUES(#{owner},#{key},#{id})")
    void alias(@Param("owner") long owner,@Param("id") long id,@Param("key") String key);
    @Update("UPDATE knowledge_concepts SET display_name=#{name},kind=#{kind} WHERE user_id=#{owner} AND id=#{id}")
    int update(@Param("owner") long owner,@Param("id") long id,@Param("name") String name,@Param("kind") String kind);
}

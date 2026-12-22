package com.fragpicker.learning.topic;

import com.fragpicker.knowledge.segment.SegmentService.Saved;
import com.fragpicker.learning.topic.TopicService.*;
import java.time.LocalDateTime;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface TopicMapper {
    record Row(long id, String requestHash, String name, String description, long revision, LocalDateTime deletedAt) {
        @Override public String toString() { return "TopicRow[id=" + id + "]"; }
    }
    String TOPICS = """
        SELECT t.id,t.name,t.description,t.revision,
            (SELECT COUNT(*) FROM learning_topic_fragments x WHERE x.topic_id=t.id AND x.user_id=t.user_id) fragment_count,
            (SELECT COUNT(*) FROM learning_topic_fragments x JOIN knowledge_segments s
                ON s.fragment_id=x.fragment_id AND s.user_id=x.user_id WHERE x.topic_id=t.id AND x.user_id=t.user_id) segment_count,
            t.created_at,t.updated_at
        FROM learning_topics t WHERE t.user_id=#{owner} AND t.deleted_at IS NULL
        """;
    @Select(TOPICS + " AND t.id=#{id}")
    Topic get(@Param("owner") long owner, @Param("id") long id);

    @Select("<script>" + TOPICS + """
        <if test="before != null">AND t.id &lt; #{before}</if>
        <if test="keyword != null">AND (LOCATE(#{keyword},t.name)&gt;0 OR LOCATE(#{keyword},t.description)&gt;0)</if>
        <if test="fragment != null">AND EXISTS(SELECT 1 FROM learning_topic_fragments m
            WHERE m.topic_id=t.id AND m.user_id=t.user_id AND m.fragment_id=#{fragment})</if>
        ORDER BY t.id DESC LIMIT #{limit}
        </script>
        """)
    @Options(timeout = 5)
    List<Topic> page(@Param("owner") long owner, @Param("keyword") String keyword, @Param("fragment") Long fragment,
                     @Param("before") Long before, @Param("limit") int limit);

    @Select("SELECT id,request_hash,name,description,revision,deleted_at FROM learning_topics WHERE user_id=#{owner} AND request_key=#{key}")
    Row byRequest(@Param("owner") long owner, @Param("key") String key);
    @Select("SELECT id,request_hash,name,description,revision,deleted_at FROM learning_topics WHERE user_id=#{owner} AND id=#{id} FOR UPDATE")
    Row lock(@Param("owner") long owner, @Param("id") long id);
    @Insert("""
        INSERT INTO learning_topics(user_id,request_key,request_hash,name,description,created_at,updated_at)
        VALUES(#{owner},#{key},#{hash},#{name},#{description},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """)
    int insert(@Param("owner") long owner, @Param("key") String key, @Param("hash") String hash,
               @Param("name") String name, @Param("description") String description);
    @Update("""
        UPDATE learning_topics SET name=#{name},description=#{description},revision=revision+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{owner} AND id=#{id} AND deleted_at IS NULL
        """)
    int edit(@Param("owner") long owner, @Param("id") long id, @Param("name") String name, @Param("description") String description);
    @Update("UPDATE learning_topics SET revision=revision+1,updated_at=UTC_TIMESTAMP(3) WHERE user_id=#{owner} AND id=#{id} AND deleted_at IS NULL")
    int touch(@Param("owner") long owner, @Param("id") long id);
    @Update("""
        UPDATE learning_topics SET name='',description='',deleted_at=UTC_TIMESTAMP(3),revision=revision+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{owner} AND id=#{id} AND deleted_at IS NULL
        """)
    int tombstone(@Param("owner") long owner, @Param("id") long id);
    @Select("SELECT id FROM fragments WHERE user_id=#{owner} AND id=#{video} FOR UPDATE")
    Long lockVideo(@Param("owner") long owner, @Param("video") long video);
    @Select("SELECT fragment_id FROM learning_topic_fragments WHERE user_id=#{owner} AND topic_id=#{id} AND fragment_id=#{video}")
    Long member(@Param("owner") long owner, @Param("id") long id, @Param("video") long video);
    @Insert("INSERT INTO learning_topic_fragments(topic_id,user_id,fragment_id,joined_at) VALUES(#{id},#{owner},#{video},UTC_TIMESTAMP(3))")
    int add(@Param("owner") long owner, @Param("id") long id, @Param("video") long video);
    @Delete("DELETE FROM learning_topic_fragments WHERE user_id=#{owner} AND topic_id=#{id} AND fragment_id=#{video}")
    int remove(@Param("owner") long owner, @Param("id") long id, @Param("video") long video);
    @Delete("DELETE FROM learning_topic_fragments WHERE user_id=#{owner} AND topic_id=#{id}")
    int clear(@Param("owner") long owner, @Param("id") long id);
    @Delete("DELETE FROM learning_plans WHERE user_id=#{owner} AND topic_id=#{id}")
    int clearPlans(@Param("owner") long owner,@Param("id") long id);

    @Select("<script>" + """
        SELECT f.id fragment_id,LEFT(COALESCE(k.display_title,m.title,f.source_host),200) title,
            m.author_name author,f.source_host,f.status,
            (SELECT COUNT(*) FROM knowledge_segments s WHERE s.fragment_id=f.id AND s.user_id=f.user_id) segment_count,x.joined_at
        FROM learning_topic_fragments x JOIN fragments f ON f.id=x.fragment_id AND f.user_id=x.user_id
        LEFT JOIN fragment_knowledge k ON k.fragment_id=f.id AND k.user_id=f.user_id
        LEFT JOIN fragment_video_metadata m ON m.fragment_id=f.id AND m.user_id=f.user_id
        WHERE x.user_id=#{owner} AND x.topic_id=#{topic}
        <if test="before != null">AND f.id &lt; #{before}</if>
        <if test="keyword != null">AND (LOCATE(#{keyword},COALESCE(k.display_title,m.title,f.source_host))&gt;0 OR LOCATE(#{keyword},m.author_name)&gt;0)</if>
        ORDER BY f.id DESC LIMIT #{limit}
        </script>
        """)
    @Options(timeout = 5)
    List<Video> videos(@Param("owner") long owner, @Param("topic") long topic, @Param("before") Long before,
                       @Param("limit") int limit, @Param("keyword") String keyword);

    @Select("<script>" + com.fragpicker.knowledge.segment.SegmentMapper.COLUMNS + """
        AND EXISTS(SELECT 1 FROM learning_topic_fragments x WHERE x.user_id=s.user_id
            AND x.fragment_id=s.fragment_id AND x.topic_id=#{topic})
        <if test="fragment != null">AND s.fragment_id=#{fragment}</if>
        <if test="before != null">AND s.id &lt; #{before}</if>
        <if test="keyword != null">AND (LOCATE(#{keyword},s.note)&gt;0 OR LOCATE(#{keyword},COALESCE(k.display_title,m.title,''))&gt;0)</if>
        ORDER BY s.id DESC LIMIT #{limit}
        </script>
        """)
    @Options(timeout = 5)
    List<Saved> segments(@Param("user") long owner, @Param("topic") long topic, @Param("fragment") Long fragment,
                         @Param("before") Long before, @Param("limit") int limit, @Param("keyword") String keyword);
}

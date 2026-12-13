package com.fragpicker.knowledge.intent;

import com.fragpicker.knowledge.intent.IntentService.Item;
import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface IntentMapper {
    String SELECT = """
        SELECT f.id AS fragment_id, COALESCE(i.kind,'NONE') AS kind, i.custom_label,
               COALESCE(i.revision,0) AS revision, LEFT(COALESCE(k.display_title,m.title,f.source_host),200) AS title
        FROM fragments f
        LEFT JOIN collection_intents i ON i.fragment_id=f.id AND i.user_id=f.user_id
        LEFT JOIN fragment_knowledge k ON k.fragment_id=f.id AND k.user_id=f.user_id
        LEFT JOIN fragment_video_metadata m ON m.fragment_id=f.id AND m.user_id=f.user_id
        WHERE f.user_id=#{owner}
        """;

    @Select(SELECT + " AND f.id=#{id}")
    Item get(@Param("owner") long owner, @Param("id") long id);

    @Select("<script>" + SELECT + """
        <choose>
            <when test="kind == null">AND i.kind != 'NONE'</when>
            <when test="kind == 'NONE'">AND (i.kind IS NULL OR i.kind='NONE')</when>
            <otherwise>AND i.kind=#{kind}</otherwise>
        </choose>
        <if test="keyword != null">AND LOCATE(#{keyword},i.custom_label) &gt; 0</if>
        <if test="before != null">AND f.id &lt; #{before}</if>
        ORDER BY f.id DESC LIMIT #{limit}
        </script>
        """)
    @Options(timeout = 5)
    List<Item> list(@Param("owner") long owner, @Param("kind") String kind, @Param("keyword") String keyword,
                    @Param("before") Long before, @Param("limit") int limit);

    @Select("SELECT id FROM fragments WHERE user_id=#{owner} AND id=#{id} FOR UPDATE")
    Long lock(@Param("owner") long owner, @Param("id") long id);

    @Insert("""
        INSERT INTO collection_intents(user_id,fragment_id,kind,custom_label,updated_at)
        VALUES (#{owner},#{id},#{kind},#{label},UTC_TIMESTAMP(3))
        """)
    int insert(@Param("owner") long owner, @Param("id") long id, @Param("kind") String kind, @Param("label") String label);

    @Update("""
        UPDATE collection_intents SET kind=#{kind},custom_label=#{label},revision=revision+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{owner} AND fragment_id=#{id} AND revision=#{revision}
        """)
    int replace(@Param("owner") long owner, @Param("id") long id, @Param("kind") String kind,
                @Param("label") String label, @Param("revision") long revision);
}

package com.fragpicker.knowledge.similarity;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface ResourceMatchMapper {
    record Match(long fragmentId, String title, boolean sameLink, boolean samePlatformResource, boolean sameFile) {
        @Override public String toString() { return "Match[" + fragmentId + "]"; }
    }
    record Source(long id, String platform, String resourceKey, String sha256) {
        @Override public String toString() { return "Source[" + id + "]"; }
    }

    @Insert("""
        INSERT INTO fragment_platform_keys(user_id,fragment_id,platform,resource_key)
        VALUES(#{owner},#{id},#{key.platform},#{key.resourceKey})
        """)
    int save(@Param("owner") long owner, @Param("id") long id, @Param("key") PlatformKey key);

    @Select("""
        SELECT f.id,p.platform,p.resource_key,m.sha256 FROM fragments f
        LEFT JOIN fragment_platform_keys p ON p.user_id=f.user_id AND p.fragment_id=f.id
        LEFT JOIN fragment_stored_media m ON m.user_id=f.user_id AND m.fragment_id=f.id AND m.kind='VIDEO'
        WHERE f.user_id=#{owner} AND f.id=#{id}
        """)
    Source source(@Param("owner") long owner, @Param("id") long id);

    @Select("""
        <script>
        WITH candidates AS (
            SELECT id,1 AS link_hit,0 AS platform_hit,0 AS file_hit FROM fragments
            WHERE user_id=#{owner} AND source_hash=SHA2(#{url},256)
            <if test="platform != null">
                UNION ALL SELECT fragment_id,0,1,0 FROM fragment_platform_keys
                WHERE user_id=#{owner} AND platform=#{platform} AND resource_key=#{key}
            </if>
            <if test="sha != null">
                UNION ALL SELECT fragment_id,0,0,1 FROM fragment_stored_media
                WHERE user_id=#{owner} AND kind='VIDEO' AND sha256=#{sha}
            </if>
        ), ranked AS (
            SELECT id,MAX(link_hit) AS same_link,MAX(platform_hit) AS same_platform_resource,MAX(file_hit) AS same_file
            FROM candidates WHERE id != #{exclude}
            GROUP BY id ORDER BY same_link DESC,same_file DESC,same_platform_resource DESC,id DESC LIMIT 21
        )
        SELECT f.id AS fragment_id,LEFT(COALESCE(k.display_title,m.title,f.source_host),200) AS title,
               r.same_link,r.same_platform_resource,r.same_file
        FROM ranked r JOIN fragments f ON f.user_id=#{owner} AND f.id=r.id
        LEFT JOIN fragment_video_metadata m ON m.user_id=f.user_id AND m.fragment_id=f.id
        LEFT JOIN fragment_knowledge k ON k.user_id=f.user_id AND k.fragment_id=f.id
        ORDER BY r.same_link DESC,r.same_file DESC,r.same_platform_resource DESC,r.id DESC
        </script>
        """)
    @Options(timeout = 5)
    List<Match> find(@Param("owner") long owner, @Param("exclude") long exclude, @Param("url") String url,
                     @Param("platform") String platform, @Param("key") String key, @Param("sha") String sha);
}

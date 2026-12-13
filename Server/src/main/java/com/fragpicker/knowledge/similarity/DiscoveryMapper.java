package com.fragpicker.knowledge.similarity;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface DiscoveryMapper {
    record Run(long userId, long fragmentId, long generation, String algorithmVersion, String status,
               long upperId, long cursorId, long initialCount, long scanned, long insufficient,
               int failures, String errorCode) {}
    record Bounds(long upperId, long total) {}
    record Hit(long fragmentId, String title, String author, String relation, Double frameScore,
               Double transcriptScore, Double knowledgeScore, boolean sameFile, boolean samePlatformResource) {
        @Override public String toString() { return "Hit[" + fragmentId + "]"; }
    }

    String RUN = """
        SELECT user_id,fragment_id,generation,algorithm_version,status,upper_id,cursor_id,
               initial_count,scanned,insufficient,failures,error_code FROM similarity_discovery
        """;
    @Select(RUN + " WHERE user_id=#{owner} AND fragment_id=#{id}")
    Run get(@Param("owner") long owner, @Param("id") long id);

    @Select(RUN + " WHERE user_id=#{owner} AND fragment_id=#{id} FOR UPDATE")
    Run lock(@Param("owner") long owner, @Param("id") long id);

    @Select(RUN + """
        WHERE status='PENDING' AND due_at<=UTC_TIMESTAMP(3)
        ORDER BY due_at,user_id,fragment_id LIMIT 1 FOR UPDATE SKIP LOCKED
        """)
    Run next();

    @Select("""
        SELECT COALESCE(MAX(id),0) AS upper_id,COUNT(*) AS total
        FROM fragments WHERE user_id=#{owner} AND id<>#{id}
        """)
    Bounds bounds(@Param("owner") long owner, @Param("id") long id);

    @Insert("""
        INSERT INTO similarity_discovery(user_id,fragment_id,generation,algorithm_version,status,upper_id,
            initial_count,due_at,started_at,updated_at)
        VALUES (#{owner},#{id},#{generation},#{version},IF(#{b.total}=0,'COMPLETE','PENDING'),
            #{b.upperId},#{b.total},UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
        """)
    void create(@Param("owner") long owner, @Param("id") long id, @Param("generation") long generation,
                @Param("version") String version, @Param("b") Bounds bounds);

    @Delete("DELETE FROM similarity_discovery WHERE user_id=#{owner} AND fragment_id=#{id}")
    void remove(@Param("owner") long owner, @Param("id") long id);

    @Update("""
        UPDATE similarity_discovery SET status='CANCELLED',updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{userId} AND fragment_id=#{fragmentId} AND generation=#{generation} AND status='PENDING'
        """)
    void cancel(Run job);

    @Select("""
        SELECT id FROM fragments WHERE user_id=#{userId} AND id>#{cursorId} AND id<=#{upperId}
            AND id<>#{fragmentId} ORDER BY id LIMIT 2
        """)
    List<Long> candidates(Run job);

    @Insert("""
        INSERT INTO similarity_discovery_hits(user_id,fragment_id,reference_id)
        VALUES (#{r.userId},#{r.fragmentId},#{candidate})
        """)
    void hit(@Param("r") Run job, @Param("candidate") long candidate);

    @Update("""
        UPDATE similarity_discovery SET cursor_id=#{cursor},scanned=scanned+#{increment},
            insufficient=insufficient+#{insufficient},status=IF(#{done},'COMPLETE','PENDING'),
            failures=0,error_code=NULL,due_at=UTC_TIMESTAMP(3),updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{r.userId} AND fragment_id=#{r.fragmentId} AND generation=#{r.generation}
        """)
    void advance(@Param("r") Run job, @Param("cursor") long cursor, @Param("increment") int increment,
                 @Param("insufficient") int insufficient, @Param("done") boolean done);

    @Update("""
        UPDATE similarity_discovery SET status=IF(failures>=2,'FAILED','PENDING'),error_code=#{error},
            due_at=TIMESTAMPADD(SECOND,5*(failures+1),UTC_TIMESTAMP(3)),failures=failures+1,updated_at=UTC_TIMESTAMP(3)
        WHERE user_id=#{r.userId} AND fragment_id=#{r.fragmentId} AND status='PENDING'
          AND generation=#{r.generation} AND cursor_id=#{r.cursorId} AND failures=#{r.failures}
        """)
    void failed(@Param("r") Run job, @Param("error") String error);

    @Select("""
        SELECT f.id AS fragment_id,LEFT(COALESCE(k.display_title,m.title,f.source_host),200) AS title,
            LEFT(m.author_name,100) AS author,s.evidence->>'$.relation' AS relation,s.frame_score,
            s.transcript_score,s.knowledge_score,s.same_file,s.same_platform_resource
        FROM similarity_discovery_hits h
        JOIN fragments f ON f.user_id=h.user_id AND f.id=h.reference_id
        JOIN fragment_similarities s ON s.user_id=h.user_id AND s.lower_id=LEAST(h.fragment_id,h.reference_id)
            AND s.higher_id=GREATEST(h.fragment_id,h.reference_id) AND s.algorithm_version=#{r.algorithmVersion}
        LEFT JOIN fragment_video_metadata m ON m.user_id=f.user_id AND m.fragment_id=f.id
        LEFT JOIN fragment_knowledge k ON k.user_id=f.user_id AND k.fragment_id=f.id
        WHERE h.user_id=#{r.userId} AND h.fragment_id=#{r.fragmentId} AND h.reference_id>#{after}
            AND s.evidence->>'$.relation' IN ('SAME_FILE','SAME_PLATFORM_RESOURCE','SIMILAR_CONTENT','RELATED_KNOWLEDGE')
        ORDER BY h.reference_id LIMIT #{size}
        """)
    List<Hit> page(@Param("r") Run job, @Param("after") long after, @Param("size") int size);
}

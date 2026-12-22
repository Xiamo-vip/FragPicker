package com.fragpicker.learning.plan;

import java.util.List;
import org.apache.ibatis.annotations.*;

@Mapper
public interface PlanSourceMapper {
    record Video(long id,String title,String status,Long durationMs) {}
    record Candidate(String sourceKey,Long segmentId,long fragmentId,long startMs,long endMs,String sourceVersion,
                     String sourceKind,Long sourceOrdinal,Integer chunkOrdinal,String content,String title) {
        @Override public String toString(){return "PlanCandidate[key="+sourceKey+"]";}
    }
    record Mention(long id,String name,long fragmentId,int chunkOrdinal,String sourceKind,long sourceOrdinal,long startMs,long endMs,String content) {
        @Override public String toString(){return "PlanMention[id="+id+"]";}
    }
    record Edge(long sourceId,long targetId,long fragmentId,String sourceKind,long sourceOrdinal,long startMs,long endMs,String content,String origin,long revision) {
        @Override public String toString(){return "PlanEdge[REDACTED]";}
    }
    @Select("""
        <script>
        SELECT f.id,LEFT(COALESCE(NULLIF(k.display_title,''),m.title,f.source_host),200) title,f.status,k.duration_ms
        FROM learning_topic_fragments x JOIN fragments f ON f.id=x.fragment_id AND f.user_id=x.user_id
        LEFT JOIN fragment_knowledge k ON k.fragment_id=f.id AND k.user_id=f.user_id
        LEFT JOIN fragment_video_metadata m ON m.fragment_id=f.id AND m.user_id=f.user_id
        WHERE x.user_id=#{owner} AND x.topic_id=#{topic}
        <if test="!selected.isEmpty()">AND f.id IN <foreach collection="selected" item="v" open="(" close=")" separator=",">#{v}</foreach></if>
        ORDER BY f.id LIMIT 51
        </script>
        """)
    List<Video> videos(@Param("owner")long owner,@Param("topic")long topic,@Param("selected")List<Long> selected);

    @Select("""
        <script>
        SELECT * FROM (
            SELECT CONCAT('S:',s.id) source_key,s.id segment_id,s.fragment_id,s.start_ms,s.end_ms,
                CONCAT('S:',s.revision) source_version,'SAVED' source_kind,NULL source_ordinal,NULL chunk_ordinal,NULL content,
                LEFT(COALESCE(NULLIF(k.display_title,''),m.title,'未命名视频'),200) title
            FROM knowledge_segments s
            LEFT JOIN fragment_knowledge k ON k.fragment_id=s.fragment_id AND k.user_id=s.user_id
            LEFT JOIN fragment_video_metadata m ON m.fragment_id=s.fragment_id AND m.user_id=s.user_id
            WHERE s.user_id=#{owner} AND s.fragment_id IN
                <foreach collection="videos" item="v" open="(" close=")" separator=",">#{v}</foreach>
            UNION ALL
            SELECT CONCAT('I:',c.fragment_id,':',c.ordinal),NULL,c.fragment_id,c.start_ms,c.end_ms,
                CONCAT(i.model_id,':',i.chunker_version,':',i.indexed_at,':',SHA2(c.content,256)),c.source_kind,
                c.source_ordinal,c.ordinal,c.content,LEFT(COALESCE(NULLIF(k.display_title,''),m.title,'未命名视频'),200)
            FROM fragment_index_chunks c JOIN fragment_indexes i ON i.fragment_id=c.fragment_id AND i.user_id=c.user_id
            LEFT JOIN fragment_knowledge k ON k.fragment_id=c.fragment_id AND k.user_id=c.user_id
            LEFT JOIN fragment_video_metadata m ON m.fragment_id=c.fragment_id AND m.user_id=c.user_id
            WHERE c.user_id=#{owner} AND c.source_kind IN ('TRANSCRIPT','OCR') AND c.source_ordinal IS NOT NULL
                AND c.start_ms IS NOT NULL AND c.end_ms IS NOT NULL AND c.fragment_id IN
                <foreach collection="videos" item="v" open="(" close=")" separator=",">#{v}</foreach>
                AND NOT EXISTS(SELECT 1 FROM knowledge_segments s WHERE s.fragment_id=c.fragment_id AND s.user_id=c.user_id)
        ) bounded ORDER BY fragment_id,start_ms,end_ms,source_key LIMIT 121
        </script>
        """)
    @Options(timeout=5)
    List<Candidate> candidates(@Param("owner")long owner,@Param("videos")List<Long> videos);

    @Select("""
        <script>
        SELECT n.id,n.display_name name,c.fragment_id,c.ordinal chunk_ordinal,c.source_kind,c.source_ordinal,c.start_ms,c.end_ms,c.content
        FROM segment_concepts s JOIN knowledge_concepts n ON n.id=s.concept_id AND n.user_id=s.user_id
        JOIN fragment_index_chunks c ON c.fragment_id=s.fragment_id AND c.user_id=s.user_id AND c.ordinal=s.chunk_ordinal
        WHERE s.user_id=#{owner} AND c.source_kind IN ('TRANSCRIPT','OCR') AND c.source_ordinal IS NOT NULL
          AND c.start_ms IS NOT NULL AND c.end_ms IS NOT NULL AND c.fragment_id IN
          <foreach collection="videos" item="v" open="(" close=")" separator=",">#{v}</foreach>
        ORDER BY c.fragment_id,c.ordinal,n.id LIMIT 1025
        </script>
        """)
    @Options(timeout=5)
    List<Mention> mentions(@Param("owner")long owner,@Param("videos")List<Long> videos);

    @Select("<script>SELECT r.effective_source source_id,r.effective_target target_id,r.fragment_id,c.source_kind,c.source_ordinal,c.start_ms,c.end_ms,c.content,r.origin,r.revision FROM ("
        +com.fragpicker.knowledge.graph.GraphMapper.EFFECTIVE+"""
        ) r JOIN fragment_index_chunks c ON c.fragment_id=r.fragment_id AND c.user_id=r.user_id AND c.ordinal=r.chunk_ordinal
        JOIN fragments f ON f.id=r.fragment_id AND f.user_id=r.user_id AND f.status='READY'
        WHERE r.effective_kind='PREREQUISITE' AND c.source_kind IN ('TRANSCRIPT','OCR') AND c.source_ordinal IS NOT NULL
          AND r.effective_target IN <foreach collection="concepts" item="v" open="(" close=")" separator=",">#{v}</foreach>
        ORDER BY r.effective_source,r.effective_target,r.fragment_id,c.ordinal LIMIT 257
        </script>
        """)
    @Options(timeout=5)
    List<Edge> prerequisites(@Param("owner")long owner,@Param("concepts")List<Long> concepts);

    @Select("SELECT id,display_name name FROM knowledge_concepts WHERE user_id=#{owner} AND id=#{id}")
    LearningPlan.Concept concept(@Param("owner")long owner,@Param("id")long id);
}

package com.fragpicker.knowledge.search;

import com.fragpicker.knowledge.index.UnicodeChunker;
import org.apache.ibatis.annotations.*;
import java.util.List;

@Mapper
public interface SearchMapper {
    // Apply within every channel's candidate query, before ranking, limits and index publication.
    String SOURCE_FILTER = """
            <if test="scope.platform != null">
                AND f.source_host
                <choose><when test="scope.platform == 'OTHER'">NOT IN</when><otherwise>IN</otherwise></choose>
                <foreach collection="scope.platformHosts()" item="host" open="(" separator="," close=")">#{host}</foreach>
            </if>
            <if test="scope.topicId != null">
                AND EXISTS (SELECT 1 FROM learning_topic_fragments tf
                    JOIN learning_topics t ON t.id=tf.topic_id AND t.user_id=tf.user_id AND t.deleted_at IS NULL
                    WHERE tf.user_id=f.user_id AND tf.fragment_id=f.id AND tf.topic_id=#{scope.topicId})
            </if>
            """;
    // Apply before each channel ranks or paginates. Missing rows and explicit clears both mean NONE.
    String INTENT_FILTER = """
            <if test="scope.intentKind != null">
                <choose>
                    <when test="scope.intentKind == 'NONE'">
                        AND NOT EXISTS (SELECT 1 FROM collection_intents ci
                            WHERE ci.user_id=f.user_id AND ci.fragment_id=f.id AND ci.kind != 'NONE')
                    </when>
                    <otherwise>
                        AND EXISTS (SELECT 1 FROM collection_intents ci
                            WHERE ci.user_id=f.user_id AND ci.fragment_id=f.id AND ci.kind=#{scope.intentKind}
                            <if test="scope.intentKeyword != null">
                                AND LOCATE(#{scope.intentKeyword},ci.custom_label) &gt; 0
                            </if>)
                    </otherwise>
                </choose>
            </if>
            """;

    record NoteHit(long fragmentId, long segmentId, int noteRank, String title, String author,
                   java.time.LocalDate businessDate, boolean video, boolean cover, long startMs, long endMs, String note) {
        @Override public String toString() { return "NoteHit[content=REDACTED]"; }
    }

    // Rank only the owner's matching rows. Manual notes need no speech or embedding index.
    @Select("""
        <script>
        WITH ranked_notes AS (
            SELECT n.id, n.fragment_id, n.user_id,
                ROW_NUMBER() OVER (PARTITION BY n.fragment_id ORDER BY n.start_ms, n.end_ms, n.id) AS note_rank,
                DENSE_RANK() OVER (ORDER BY f.business_date DESC, f.id DESC) AS video_rank
            FROM knowledge_segments n
            JOIN fragments f ON f.id=n.fragment_id AND f.user_id=n.user_id
            WHERE n.user_id=#{scope.userId} AND LOCATE(#{scope.query},n.note)&gt;0
            <if test="scope.keyword != null">AND LOCATE(#{scope.keyword},n.note)&gt;0</if>
            """ + INTENT_FILTER + SOURCE_FILTER + """
            <if test="scope.fromDate != null">AND f.business_date &gt;= #{scope.fromDate}</if>
            <if test="scope.toDate != null">AND f.business_date &lt;= #{scope.toDate}</if>
            <if test="scope.author != null">
                AND EXISTS (SELECT 1 FROM fragment_video_metadata a WHERE a.fragment_id=n.fragment_id
                    AND a.user_id=n.user_id AND LOCATE(#{scope.author},a.author_name)&gt;0)
            </if>
            <if test="scope.category != null">
                AND EXISTS (SELECT 1 FROM fragment_knowledge b WHERE b.fragment_id=n.fragment_id
                    AND b.user_id=n.user_id AND JSON_CONTAINS(b.categories,JSON_QUOTE(#{scope.category}))=1)
            </if>
        )
        SELECT x.fragment_id, x.id AS segment_id, x.note_rank,
            LEFT(COALESCE(k.display_title,m.title,'未命名视频'),500) AS title,
            LEFT(m.author_name,100) AS author, f.business_date,
            EXISTS (SELECT 1 FROM fragment_stored_media v WHERE v.user_id=x.user_id
                AND v.fragment_id=x.fragment_id AND v.kind='VIDEO') AS video,
            EXISTS (SELECT 1 FROM fragment_stored_media c WHERE c.user_id=x.user_id
                AND c.fragment_id=x.fragment_id AND c.kind='COVER') AS cover,
            n.start_ms, n.end_ms, n.note
        FROM ranked_notes x
        JOIN knowledge_segments n ON n.id=x.id AND n.user_id=x.user_id
        JOIN fragments f ON f.id=x.fragment_id AND f.user_id=x.user_id
        LEFT JOIN fragment_video_metadata m ON m.fragment_id=x.fragment_id AND m.user_id=x.user_id
        LEFT JOIN fragment_knowledge k ON k.fragment_id=x.fragment_id AND k.user_id=x.user_id
        WHERE x.video_rank &lt;= #{scope.limit} AND x.note_rank &lt;= #{perVideo}
        ORDER BY x.video_rank, x.note_rank
        </script>
        """)
    @Options(timeout = 5)
    List<NoteHit> notes(@Param("scope") SearchScope scope, @Param("perVideo") int perVideo);

    record VisualHit(long fragmentId, String title, String author, java.time.LocalDate businessDate,
                     boolean cover, long atMs, String excerpt) {
        @Override public String toString() { return "VisualHit[content=REDACTED]"; }
    }

    // Visual-only clips need neither a transcript nor a completed embedding index.
    @Select("""
        <script>
        WITH matches AS (
            SELECT v.fragment_id, v.user_id, v.at_ms,
                SUBSTRING(v.ocr_text,GREATEST(1,LOCATE(#{scope.query},v.ocr_text)-80),480) AS excerpt,
                ROW_NUMBER() OVER (PARTITION BY v.fragment_id ORDER BY v.at_ms) AS frame_rank,
                DENSE_RANK() OVER (ORDER BY f.business_date DESC, f.id DESC) AS video_rank
            FROM fragment_visual_frames v
            JOIN fragments f ON f.id=v.fragment_id AND f.user_id=v.user_id
            JOIN fragment_stored_media s ON s.user_id=v.user_id AND s.fragment_id=v.fragment_id AND s.kind='VIDEO'
            LEFT JOIN fragment_video_metadata m ON m.fragment_id=v.fragment_id AND m.user_id=v.user_id
            LEFT JOIN fragment_knowledge k ON k.fragment_id=v.fragment_id AND k.user_id=v.user_id
            WHERE v.user_id=#{scope.userId} AND v.ocr_status='OK' AND LOCATE(#{scope.query},v.ocr_text)&gt;0
            """ + INTENT_FILTER + SOURCE_FILTER + """
            <if test="scope.fromDate != null">AND f.business_date &gt;= #{scope.fromDate}</if>
            <if test="scope.toDate != null">AND f.business_date &lt;= #{scope.toDate}</if>
            <if test="scope.author != null">AND LOCATE(#{scope.author},m.author_name)&gt;0</if>
            <if test="scope.category != null">AND JSON_CONTAINS(k.categories,JSON_QUOTE(#{scope.category}))=1</if>
            <if test="scope.keyword != null">AND LOCATE(#{scope.keyword},v.ocr_text)&gt;0</if>
        )
        SELECT x.fragment_id, LEFT(COALESCE(k.display_title,m.title,'未命名视频'),500) AS title,
            LEFT(m.author_name,100) AS author,f.business_date,
            EXISTS (SELECT 1 FROM fragment_stored_media c WHERE c.user_id=x.user_id
                AND c.fragment_id=x.fragment_id AND c.kind='COVER') AS cover,x.at_ms,x.excerpt
        FROM matches x JOIN fragments f ON f.id=x.fragment_id AND f.user_id=x.user_id
        LEFT JOIN fragment_video_metadata m ON m.fragment_id=x.fragment_id AND m.user_id=x.user_id
        LEFT JOIN fragment_knowledge k ON k.fragment_id=x.fragment_id AND k.user_id=x.user_id
        WHERE x.video_rank &lt;= #{scope.limit} AND x.frame_rank &lt;= #{perVideo}
        ORDER BY x.video_rank, x.at_ms
        </script>
        """)
    @Options(timeout = 5)
    List<VisualHit> visual(@Param("scope") SearchScope scope, @Param("perVideo") int perVideo);

    String FROM = """
            FROM fragment_indexes i JOIN fragments f ON f.id = i.fragment_id AND f.user_id = i.user_id
            JOIN fragment_knowledge k ON k.fragment_id = i.fragment_id AND k.user_id = i.user_id
            LEFT JOIN fragment_video_metadata m ON m.fragment_id = i.fragment_id AND m.user_id = i.user_id
            """;
    String FILTER = """
            WHERE i.user_id = #{scope.userId} AND f.status = 'READY' AND i.model_id = #{model} AND i.dimensions = 512
            AND i.chunker_version IN (#{chunker},'""" + UnicodeChunker.LEGACY_VERSION + "') " + """
            """ + INTENT_FILTER + SOURCE_FILTER + """
            <if test="scope.fromDate != null">AND f.business_date &gt;= #{scope.fromDate}</if>
            <if test="scope.toDate != null">AND f.business_date &lt;= #{scope.toDate}</if>
            <if test="scope.category != null">AND JSON_CONTAINS(k.categories, JSON_QUOTE(#{scope.category})) = 1</if>
            <if test="scope.author != null">AND LOCATE(#{scope.author}, m.author_name) &gt; 0</if>
            <if test="scope.keyword != null">AND (
                LOCATE(#{scope.keyword}, m.title) &gt; 0 OR LOCATE(#{scope.keyword}, m.author_name) &gt; 0 OR LOCATE(#{scope.keyword}, f.note) &gt; 0
                OR LOCATE(#{scope.keyword}, k.summary) &gt; 0 OR LOCATE(#{scope.keyword}, k.enriched_summary) &gt; 0
                OR LOCATE(#{scope.keyword}, CAST(k.keywords AS CHAR)) &gt; 0 OR LOCATE(#{scope.keyword}, CAST(k.bullet_points AS CHAR)) &gt; 0
                OR EXISTS (SELECT 1 FROM fragment_visual_frames kw WHERE kw.fragment_id=i.fragment_id AND kw.user_id=i.user_id
                    AND kw.ocr_status='OK' AND LOCATE(#{scope.keyword},kw.ocr_text) &gt; 0)
                OR EXISTS (SELECT 1 FROM fragment_sentences kw WHERE kw.fragment_id = i.fragment_id AND kw.user_id = i.user_id AND LOCATE(#{scope.keyword}, kw.content) &gt; 0)
                OR EXISTS (SELECT 1 FROM fragment_key_points kw WHERE kw.fragment_id = i.fragment_id AND kw.user_id = i.user_id AND LOCATE(#{scope.keyword}, kw.content) &gt; 0))</if>
            """;
    @Select("<script>SELECT COALESCE(SUM(i.chunk_count), 0) " + FROM + FILTER + "</script>")
    long countChunks(@Param("scope") SearchScope scope, @Param("model") String model, @Param("chunker") String chunker);
    @Select("""
            <script>SELECT c.fragment_id, c.ordinal, c.source_kind, c.source_ordinal, c.start_ms, c.end_ms, c.content, c.embedding
            """ + FROM + " JOIN fragment_index_chunks c ON c.fragment_id = i.fragment_id AND c.user_id = i.user_id " + FILTER + """
            AND (c.fragment_id &gt; #{afterFragment} OR (c.fragment_id = #{afterFragment} AND c.ordinal &gt; #{afterOrdinal}))
            ORDER BY c.fragment_id, c.ordinal LIMIT #{size}</script>
            """)
    List<SearchChunk> page(@Param("scope") SearchScope scope, @Param("model") String model, @Param("chunker") String chunker,
                           @Param("afterFragment") long afterFragment, @Param("afterOrdinal") int afterOrdinal, @Param("size") int size);
    @Select("""
            <script>SELECT f.id AS fragment_id, LEFT(COALESCE(k.display_title, m.title), 500) AS title, LEFT(m.author_name, 100) AS author, f.business_date,
                LEFT(COALESCE(k.enriched_summary, k.summary), 2000) AS summary, CAST(k.categories AS CHAR) AS categories,
                EXISTS (SELECT 1 FROM fragment_stored_media v WHERE v.fragment_id = f.id AND v.user_id = f.user_id AND v.kind = 'VIDEO') AS video,
                EXISTS (SELECT 1 FROM fragment_stored_media c WHERE c.fragment_id = f.id AND c.user_id = f.user_id AND c.kind = 'COVER') AS cover, k.introduction
            """ + FROM + FILTER + " AND f.id = #{id}</script>")
    SearchCard card(@Param("scope") SearchScope scope, @Param("model") String model, @Param("chunker") String chunker, @Param("id") long id);

    record Stamp(long fragmentId, int chunkCount, java.time.LocalDateTime indexedAt, String chunkerVersion) {}

    @Select("<script>SELECT i.fragment_id,i.chunk_count,i.indexed_at,i.chunker_version " + FROM + FILTER
            + " ORDER BY i.fragment_id LIMIT 30001</script>")
    @Options(timeout = 5)
    List<Stamp> stamps(@Param("scope") SearchScope scope, @Param("model") String model,
                       @Param("chunker") String chunker);

    @Select("""
            <script>SELECT c.fragment_id, c.ordinal, c.source_kind, c.source_ordinal, c.start_ms, c.end_ms, c.content, c.embedding
            """ + FROM + " JOIN fragment_index_chunks c ON c.fragment_id = i.fragment_id AND c.user_id = i.user_id " + FILTER + """
            AND (c.fragment_id,c.ordinal) IN
            <foreach collection="keys" item="k" separator="," open="(" close=")">
                (#{k.fragmentId},#{k.ordinal})
            </foreach>
            ORDER BY c.fragment_id,c.ordinal</script>
            """)
    @Options(timeout = 5)
    List<SearchChunk> evidence(@Param("scope") SearchScope scope, @Param("model") String model,
                               @Param("chunker") String chunker, @Param("keys") List<HybridIndex.Key> keys);
}

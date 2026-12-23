package com.fragpicker;

import com.fragpicker.auth.*;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.KnowledgeResultMapper;
import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import com.fragpicker.knowledge.index.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Lazy;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import java.util.*;
import static org.assertj.core.api.Assertions.assertThat;

/** Explicit opt-in: retained fixtures only in the disposable database owned by Test-MySql.ps1. */
@SpringBootTest
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named = "DB_TEST_URL", matches = ".+/fragpicker_test\\?.+")
@EnabledIfEnvironmentVariable(named = "ANDROID_KNOWLEDGE_FIXTURE", matches = "true")
class AndroidKnowledgeFixtureTest {
    @Autowired com.fragpicker.chat.ChatSessionService sessions;
    @Autowired com.fragpicker.chat.persistence.ChatTurnStore turns;
    @Autowired com.fragpicker.knowledge.search.SearchService search;
    @Autowired RegistrationService registrations;
    @Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired IndexStore indexes;
    @Autowired @Lazy LocalEmbeddingService embeddings;
    @Autowired JdbcTemplate jdbc;
    @Autowired org.springframework.beans.factory.ObjectProvider<com.fragpicker.integration.visual.VisualClient> visual;
    @Autowired com.fragpicker.digest.DigestStore digests;
    @Autowired com.fragpicker.knowledge.claim.ClaimService claims;
    @Autowired com.fragpicker.knowledge.claim.ClaimMapper claimData;
    @Autowired com.fragpicker.knowledge.claim.ClaimRelationService comparisons;
    @Autowired com.fragpicker.knowledge.EnrichmentStore enrichment;
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("DB_TEST_URL"));
        registry.add("spring.datasource.username", () -> System.getenv("DB_TEST_USERNAME"));
        registry.add("spring.datasource.password", () -> System.getenv("DB_TEST_PASSWORD"));
    }
    @Test void preparesOwnedAndForeignIndexedTeachingSourcesForDeviceVerification() {
        long owner = registrations.register(new RegisterRequest("android_fixture", "Android-fixture-123!")).id();
        long foreign = registrations.register(new RegisterRequest("android_foreign", "Android-fixture-123!")).id();
        long fragment = source(owner, "导数与瞬时变化率课程"); long foreignFragment=source(foreign, "其他人的秘密数学课程");
        if ("true".equals(System.getenv("ANDROID_GRAPH_FIXTURE"))) {
            jdbc.update("UPDATE fragment_knowledge SET keywords=JSON_ARRAY('导数','极限','切线') WHERE user_id IN (?,?)", owner, foreign);
            jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'机密概念') WHERE fragment_id=? AND user_id=?", foreignFragment, foreign);
            jdbc.update("UPDATE fragment_knowledge SET keywords=JSON_ARRAY('机密概念','导数') WHERE user_id=?", foreign);
        }
        if ("true".equals(System.getenv("ANDROID_ACTION_FIXTURE"))) {
            jdbc.update("UPDATE fragment_sentences SET content='导数描述函数的瞬时变化率。先创建一个求导练习项目。然后运行求导测试。' WHERE fragment_id=? AND user_id=?", fragment, owner);
        }
        var worker = new IndexWorker(indexes, embeddings);
        assertThat(worker.runOnce()).isTrue(); assertThat(worker.runOnce()).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM fragments WHERE id = ?", String.class, fragment)).isEqualTo("READY");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragments WHERE status = 'READY'", Integer.class)).isEqualTo(2);
        var request = new com.fragpicker.knowledge.search.SearchRequest(
                "导数描述函数的瞬时变化率", null, null, null, null, null, 1);
        var hit = search.hybridSegments(owner, request, 3).items().stream()
                .filter(h -> h.fragmentId() == fragment && "TRANSCRIPT".equals(h.match().sourceKind()))
                .findFirst().orElseThrow();
        long session = sessions.create(owner, UUID.randomUUID().toString(),
                new com.fragpicker.chat.CreateSessionRequest("核对导数原文")).sessionId();
        var ticket = turns.begin(owner, session, UUID.randomUUID().toString(), "导数是什么？").turn();
        String answer = "导数描述函数的瞬时变化率[资料" + fragment + "#" + hit.match().chunkOrdinal() + "]";
        assertThat(turns.complete(ticket, new com.fragpicker.chat.turn.ChatTurnResult(
                answer, List.of(hit), false, 2, 1))).isTrue();
        if ("1".equals(System.getenv("ANDROID_CLIP_FIXTURE"))) {
            var result = visual.getObject().analyze(java.nio.file.Path.of(System.getenv("VISUAL_TEST_SHAPES")), true);
            var blue = result.frames().get(1);
            assertThat(blue.atMs()).isEqualTo(1000);
            assertThat(blue.ocr()).isNull();
            for (long[] pair : List.of(new long[]{owner, fragment}, new long[]{foreign, foreignFragment})) {
                jdbc.update("""
                    INSERT INTO fragment_visual_frames
                    (fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status)
                    VALUES (?,?,?,?,'test-private','fixture-shape',REPEAT('c',64),?,'DISABLED')
                    """, pair[1], pair[0], blue.atMs(), blue.dHash(), blue.jpegBase64().length);
                if ("1".equals(System.getenv("ANDROID_CAPTION_FIXTURE"))) {
                    var caption = blue.caption();
                    assertThat(caption.text()).containsIgnoringCase("blue");
                    jdbc.update("""
                        UPDATE fragment_visual_frames SET caption_status='OK', caption_text=?, caption_model=?
                        WHERE fragment_id=? AND user_id=? AND at_ms=?
                        """, caption.text(), caption.model(), pair[1], pair[0], blue.atMs());
                }
                jdbc.update("""
                    INSERT INTO visual_embeddings(fragment_id,user_id,at_ms,status,model_version,vector_bytes)
                    VALUES (?,?,?,'OK',?,?)
                    """, pair[1], pair[0], blue.atMs(), blue.semantic().model(), VectorCodec.encode(blue.semantic().vector()));
            }
        }
        digest(owner,fragment,"今天学习了导数与瞬时变化率，先理解极限，再练习求导。");
        digest(foreign,foreignFragment,"其他人的秘密每日总结");
        if ("true".equals(System.getenv("ANDROID_GRAPH_FIXTURE"))) {
            // Shared concept, different domain: the device must scope graph AND source evidence.
            long technical = source(owner, "技术领域中的导数应用");
            String technicalText = "导数用于技术独有概念的变化分析。";
            jdbc.update("UPDATE fragment_knowledge SET summary=?, enriched_summary=?, bullet_points=JSON_ARRAY(?), categories=JSON_ARRAY('TECHNOLOGY'), keywords=JSON_ARRAY('导数','技术独有概念') WHERE fragment_id=? AND user_id=?",
                    technicalText, technicalText, technicalText, technical, owner);
            jdbc.update("UPDATE fragment_sentences SET content=? WHERE fragment_id=? AND user_id=?", technicalText, technical, owner);
            jdbc.update("UPDATE fragment_key_points SET content=? WHERE fragment_id=? AND user_id=?", technicalText, technical, owner);
            jdbc.update("UPDATE fragment_visual_frames SET ocr_text=? WHERE fragment_id=? AND user_id=?", technicalText, technical, owner);
            assertThat(worker.runOnce()).isTrue();
            assertThat(jdbc.queryForObject("SELECT status FROM fragments WHERE id=?", String.class, technical)).isEqualTo("READY");
        }
        if ("1".equals(System.getenv("ANDROID_DISCOVERY_FIXTURE"))) {
            long second = source(owner, "另一位老师讲导数");
            jdbc.update("UPDATE fragment_stored_media SET sha256=REPEAT('d',64) WHERE fragment_id=? AND kind='VIDEO'", second);
            jdbc.update("UPDATE visual_jobs SET source_sha256=REPEAT('d',64) WHERE fragment_id=?", second);
            assertThat(worker.runOnce()).isTrue();
        }
        if ("true".equals(System.getenv("ANDROID_CLAIMS_FIXTURE"))) {
            comparison(owner,fragment,worker);
            comparison(foreign,foreignFragment,worker);
            assertThat(comparisons.page(owner,null,null,null,0,20,false).items()).hasSize(1);
            assertThat(comparisons.page(foreign,null,null,null,0,20,false).items()).hasSize(1);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage",Integer.class)).isZero();
        }
    }
    private void comparison(long owner,long original,IndexWorker worker) {
        var source=jdbc.queryForObject("SELECT content FROM fragment_sentences WHERE fragment_id=? AND user_id=? AND ordinal=0",String.class,original,owner);
        var content=new com.fragpicker.knowledge.claim.ClaimContent("导数与变化率","导数描述函数的瞬时变化率",List.of(),List.of("曲线切线斜率"),"TRANSCRIPT",0,source);
        var old=claims.create(owner,new com.fragpicker.knowledge.claim.ClaimService.Create(original,content,"测试笔记，不作为视频原文")).claim();
        long second=source(owner,"另一位作者谈导数");
        jdbc.update("UPDATE fragment_video_metadata SET author_name='作者甲' WHERE fragment_id=?",original);
        jdbc.update("UPDATE fragment_video_metadata SET author_name='作者乙' WHERE fragment_id=?",second);
        jdbc.update("UPDATE ingestion_jobs SET stage='KNOWLEDGE_PENDING',next_attempt_at='2000-01-01' WHERE fragment_id=?",second);
        jdbc.update("UPDATE fragments SET status='KNOWLEDGE_PENDING' WHERE id=?",second);
        var lease=enrichment.claim().orElseThrow();assertThat(lease.fragmentId()).isEqualTo(second);
        var prior=enrichment.priorClaims(lease,enrichment.source(lease));assertThat(prior.items()).anyMatch(p->p.id()==old.id());
        var relation=new com.fragpicker.knowledge.claim.ClaimComparison.Candidate(0,old.id(),com.fragpicker.knowledge.claim.ClaimComparison.Kind.COMPLEMENTARY,
            "教学夹具分析候选：两侧围绕变化率与切线相互补充，原文没有明确条件，仍需人工核对。",source,source);
        var result=new com.fragpicker.knowledge.EnrichmentResult("导数与变化率",List.of("核对两位作者的原文"),List.of(com.fragpicker.knowledge.EnrichmentResult.Category.LEARNING),"导数原文对照","核对适用条件",List.of(),
            new com.fragpicker.knowledge.EnrichmentResult.ClaimExtraction(List.of(content),List.of(relation)));
        assertThat(enrichment.complete(lease,result,"device-fixture-not-a-live-model",enrichment.evidence(lease),prior)).isTrue();assertThat(worker.runOnce()).isTrue();
        assertThat(comparisons.page(owner,original,second,null,0,20,false).items()).hasSize(1);
    }
    private void digest(long owner,long fragment,String summary) {
        var day=jdbc.queryForObject("SELECT business_date FROM fragments WHERE id=?",java.time.LocalDate.class,fragment);
        digests.enqueue(owner,day,java.time.LocalDateTime.of(2000,1,1,0,0),false);
        var lease=digests.claim().orElseThrow(); digests.snapshot(lease);
        assertThat(digests.complete(lease,new com.fragpicker.digest.DigestPiece(owner,day,1,1,summary,
            List.of(new com.fragpicker.digest.DigestPoint("通过切线斜率理解导数",List.of(fragment))),
            List.of(com.fragpicker.knowledge.EnrichmentResult.Category.LEARNING),List.of("导数","变化率")))).isTrue();
        jdbc.update("UPDATE daily_digest_changes SET scheduled_version=version WHERE user_id=? AND business_date=?",owner,day);
    }
    private long source(long owner, String title) {
        String summary = "导数描述函数的瞬时变化率。用差商极限求导，可以计算曲线切线斜率，建议先学习极限再练习求导。";
        var item = submissions.submit(owner, UUID.randomUUID().toString(), new SubmissionRequest("https://b23.tv/" + UUID.randomUUID(), "设备来源卡片测试"));
        knowledge.insert(item.fragmentId(), owner, 3000, summary, "[]");
        jdbc.update("UPDATE fragment_knowledge SET enriched_summary = ?, bullet_points = JSON_ARRAY(?), categories = JSON_ARRAY('LEARNING'), enrichment_model = 'fixture', enriched_at = UTC_TIMESTAMP(3) WHERE fragment_id = ?", summary, summary, item.fragmentId());
        jdbc.update("INSERT INTO fragment_sentences (fragment_id,user_id,ordinal,paragraph_id,speaker_id,sentence_id,start_ms,end_ms,content) VALUES (?,?,0,0,'1',0,0,3000,?)", item.fragmentId(), owner, summary);
        jdbc.update("INSERT INTO fragment_key_points (fragment_id,user_id,ordinal,sentence_id,start_ms,end_ms,content) VALUES (?,?,0,0,0,1500,'通过切线斜率理解导数'),(?,?,1,0,1500,3000,'用差商极限求导')", item.fragmentId(), owner, item.fragmentId(), owner);
        jdbc.update("UPDATE ingestion_jobs SET stage = 'INDEX_PENDING' WHERE id = ?", item.jobId());
        jdbc.update("UPDATE fragments SET status = 'INDEX_PENDING' WHERE id = ?", item.fragmentId());
        jdbc.update("INSERT INTO fragment_video_metadata (fragment_id,user_id,title,video_url,parsed_at) VALUES (?,?,?,'https://example.com/test-only.mp4',UTC_TIMESTAMP(3))", item.fragmentId(), owner, title);
        for (String kind : List.of("VIDEO", "COVER")) jdbc.update("INSERT INTO fragment_stored_media (fragment_id,user_id,kind,bucket,object_key,size_bytes,sha256,content_type,stored_at) VALUES (?,?,?,'test-private',?,10,REPEAT('a',64),?,UTC_TIMESTAMP(3))", item.fragmentId(), owner, kind, "android-fixture/" + kind, kind.equals("VIDEO") ? "video/mp4" : "image/jpeg");
        jdbc.update("""
            INSERT INTO visual_jobs (user_id,fragment_id,source_sha256,status,due_at,created_at,updated_at)
            VALUES (?,?,REPEAT('a',64),'READY',NOW(),NOW(),NOW())
            """, owner, item.fragmentId());
        jdbc.update("""
            INSERT INTO fragment_visual_frames
            (fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence)
            VALUES (?,?,2000,REPEAT('a',64),'test-private','fixture-frame',REPEAT('b',64),64,'OK',?,JSON_OBJECT())
            """, item.fragmentId(), owner, "画面原文：导数公式");
        return item.fragmentId();
    }
}

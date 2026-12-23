package com.fragpicker.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fragpicker.integration.aliyun.AliyunCredentialsProperties;
import com.fragpicker.integration.oss.*;
import com.fragpicker.user.*;
import com.fragpicker.integration.visual.VisualClient;
import org.springframework.beans.factory.ObjectProvider;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named = "DB_TEST_URL", matches = ".+")
class FragmentMediaIntegrationTest {
    @Autowired TestRestTemplate http;
    @Autowired ObjectProvider<VisualClient> visualClients;
    @Autowired JdbcTemplate jdbc;
    @Autowired StoredMediaMapper media;
    @Autowired UserAccountMapper users;
    @Autowired PasswordEncoder passwords;
    @MockitoBean OssMediaStorage storage;
    private final List<Long> owned = new ArrayList<>();
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("DB_TEST_URL"));
        registry.add("spring.datasource.username", () -> System.getenv("DB_TEST_USERNAME"));
        registry.add("spring.datasource.password", () -> System.getenv("DB_TEST_PASSWORD"));
        String prefix = "fragpicker.integrations.visual.";
        registry.add(prefix + "enabled", FragmentMediaIntegrationTest::clipEnabled);
        registry.add(prefix + "semantic", FragmentMediaIntegrationTest::clipEnabled);
        if (clipEnabled()) {
            registry.add(prefix + "endpoint", () -> System.getenv("VISUAL_TEST_URL"));
            registry.add(prefix + "token", () -> System.getenv("VISUAL_TEST_TOKEN"));
            registry.add(prefix + "ocr", () -> false);
            registry.add("fragpicker.knowledge.search.image-min-similarity", () -> 0.30);
        }
        registry.add("fragpicker.integrations.oss.enabled", () -> false);
        registry.add("fragpicker.integrations.oss.bucket", () -> liveEnabled() ? System.getenv("OSS_BUCKET") : "test-bucket");
    }
    static boolean liveEnabled() { return "true".equals(System.getenv("PLAYBACK_TEST_ENABLED")); }
    @BeforeEach void sign() {
        when(storage.signedGet(anyLong(), anyLong(), any(), anyString())).thenReturn(new SignedMediaUrl(URI.create("https://test-bucket.oss-cn-shenzhen.aliyuncs.com/private?signature=test-only"), Instant.now().plusSeconds(300)));
    }
    @AfterEach void cleanup() { for (long owner : owned) jdbc.update("DELETE FROM users WHERE id = ?", owner); }

    private static boolean clipEnabled() {
        return "1".equals(System.getenv("RUN_CLIP_TESTS")) && "1".equals(System.getenv("VISUAL_TEST_LOCAL"));
    }

    private ResponseEntity<JsonNode> images(Owner owner, String suffix, Object query) {
        return http.postForEntity("/api/v1/search/images" + suffix,
                new HttpEntity<>(query, headers(owner.token())), JsonNode.class);
    }

    @Test void imageSearchValidatesRequestBeforeInference() {
        var owner = login();
        assertThat(images(owner, "", Map.of("query", " ")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(images(owner, "?perVideo=11", Map.of("query", "图形")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        if (!clipEnabled()) {
            var disabled = images(owner, "", Map.of("query", "图形"));
            assertThat(disabled.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
            assertThat(disabled.getBody().path("code").asText()).isEqualTo("IMAGE_SEARCH_DISABLED");
        }
    }

    private long imageFixture(Owner owner, VisualClient.Embedding embedding,
                              long start, int repeats) {
        long id = submit(owner.token());
        seed(owner.id(), id, MediaKind.VIDEO);
        jdbc.update("""
            INSERT INTO visual_jobs (user_id,fragment_id,source_sha256,status,due_at,created_at,updated_at)
            VALUES (?,?,REPEAT('a',64),'IMAGE_ONLY',NOW(),NOW(),NOW())
            """, owner.id(), id);
        var vector = com.fragpicker.knowledge.index.VectorCodec.encode(embedding.vector());
        for (int i = 0; i < repeats; i++) {
            long at = start + i * 1000L;
            jdbc.update("""
                INSERT INTO fragment_visual_frames
                  (fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status)
                VALUES (?,?,?,REPEAT('a',64),'test-bucket','private-key',REPEAT('b',64),64,'DISABLED')
                """, id, owner.id(), at);
            jdbc.update("""
                INSERT INTO visual_embeddings(fragment_id,user_id,at_ms,status,model_version,vector_bytes)
                VALUES (?,?,?,'OK',?,?)
                """, id, owner.id(), at, embedding.model(), vector);
        }
        return id;
    }

    @Test
    @EnabledIfEnvironmentVariable(named="RUN_CLIP_TESTS", matches="1")
    @EnabledIfEnvironmentVariable(named="VISUAL_TEST_LOCAL", matches="1")
    void retrievesUnlabelledFramesByMeaningAcrossVideosAndPageBoundary() {
        var frames = visualClients.getObject().analyze(Path.of(System.getenv("VISUAL_TEST_SHAPES")), true).frames();
        assertThat(frames).hasSize(2);
        assertThat(frames).allMatch(f -> f.ocr() == null);
        var owner = login();
        var other = login();
        long red = imageFixture(owner, frames.get(0).semantic(), 0, 129);
        long blue = imageFixture(owner, frames.get(1).semantic(), 1000, 1);
        var query = Map.of("query", "蓝色的正方形", "userId", other.id());
        var response = images(owner, "", query);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody().path("scannedFrames").asInt()).isEqualTo(130);
        var items = response.getBody().path("items");
        assertThat(items).hasSize(2);
        assertThat(items.at("/0/fragmentId").asLong()).isEqualTo(blue);
        assertThat(items.at("/0/match/startMs").asLong()).isEqualTo(1000);
        assertThat(items.at("/0/match/sourceKind").asText()).isEqualTo("IMAGE_SIMILARITY");
        assertThat(items.at("/0/match").hasNonNull("endMs")).isFalse();
        assertThat(items.toString()).doesNotContain("private-key", "test-bucket", "vectorBytes");
        var unified = http.postForEntity("/api/v1/search/unified",
                new HttpEntity<>(query, headers(owner.token())), JsonNode.class).getBody();
        assertThat(unified.path("unavailable")).isEmpty();
        assertThat(unified.at("/items/0/fragmentId").asLong()).isEqualTo(blue);
        assertThat(unified.at("/items/0/evidence/0/channel").asText()).isEqualTo("IMAGES");
        assertThat(unified.toString()).doesNotContain("private-key", "test-bucket", "vectorBytes");
        jdbc.update("INSERT INTO collection_intents(user_id,fragment_id,kind,updated_at) VALUES (?,?,'PROJECT',NOW())", owner.id(), blue);
        var scoped = images(owner, "", Map.of("query","蓝色的正方形","intentKind","PROJECT")).getBody();
        assertThat(scoped.path("scannedFrames").asInt()).isEqualTo(1);
        assertThat(scoped.at("/items/0/fragmentId").asLong()).isEqualTo(blue);
        var reverse = images(owner, "", Map.of("query", "红色的圆形", "limit", 1)).getBody().path("items");
        assertThat(reverse).hasSize(1);
        assertThat(reverse.at("/0/fragmentId").asLong()).isEqualTo(red);
        assertThat(reverse.at("/0/match/startMs").asLong(-1)).isZero();
        assertThat(images(other, "?userId=" + owner.id(), query).getBody().path("scannedFrames").asInt(-1)).isZero();
        assertThat(images(owner, "", Map.of("query", "蓝色的正方形", "keyword", "无文字"))
                .getBody().path("items")).isEmpty();
        jdbc.update("UPDATE visual_embeddings SET model_version='old-model' WHERE fragment_id=?", red);
        jdbc.update("DELETE FROM fragments WHERE id=?", blue);
        assertThat(images(owner, "", query).getBody().path("scannedFrames").asInt(-1)).isZero();
    }

    @Test void searchesScreenTextWithoutSpeechOrEmbeddingAndKeepsTimePoints() {
        var owner = login();
        var other = login();
        long id = submit(owner.token());
        seed(owner.id(), id, MediaKind.VIDEO);
        jdbc.update("""
            INSERT INTO visual_jobs (user_id,fragment_id,source_sha256,status,due_at,created_at,updated_at)
            VALUES (?,?,REPEAT('a',64),'PARTIAL',NOW(),NOW(),NOW())
            """, owner.id(), id);
        for (int i = 0; i < 4; i++) jdbc.update("""
            INSERT INTO fragment_visual_frames
            (fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence)
            VALUES (?,?,?,REPEAT('a',64),'test-bucket','private-key',REPEAT('b',64),64,'OK',?,JSON_OBJECT())
            """, id, owner.id(), 2000*i, "说明".repeat(400) + "Excel 求和 %_ " + i);
        String url = "/api/v1/search/visual";
        jdbc.update("INSERT INTO collection_intents(user_id,fragment_id,kind,updated_at) VALUES (?,?,'PROJECT',NOW())", owner.id(), id);
        var excluded = new HttpEntity<>(Map.of("query","求和","intentKind","NONE"), headers(owner.token()));
        assertThat(http.postForEntity(url, excluded, JsonNode.class).getBody().path("items")).isEmpty();
        var included = new HttpEntity<>(Map.of("query","求和","intentKind","PROJECT"), headers(owner.token()));
        assertThat(http.postForEntity(url, included, JsonNode.class).getBody().path("items")).hasSize(3);
        var query = Map.of("query", "求和", "keyword", "%_", "userId", other.id());
        var request = new HttpEntity<>(query, headers(owner.token()));
        var response = http.postForEntity(url, request, JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        var items = response.getBody().path("items");
        assertThat(items).hasSize(3);
        assertThat(items.at("/0/match/sourceKind").asText()).isEqualTo("OCR");
        assertThat(items.at("/0/match/startMs").asLong(-1)).isZero();
        assertThat(items.at("/0/match/endMs").asLong(-1)).isEqualTo(-1);
        assertThat(items.at("/1/match/text").asText()).contains("求和 %_ 1").hasSizeLessThan(480);
        assertThat(items.toString()).doesNotContain("private-key", "test-bucket", "semanticScore");
        assertThat(http.postForEntity(url + "?perVideo=10", request, JsonNode.class)
                .getBody().at("/items/3/match/startMs").asLong()).isEqualTo(6000);
        assertThat(http.postForEntity(url + "?perVideo=0", request, JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.postForEntity(url, new HttpEntity<>(query, headers(other.token())), JsonNode.class)
                .getBody().path("items")).isEmpty();
        String unified = "/api/v1/search/unified";
        jdbc.update("""
                INSERT INTO knowledge_segments(user_id,fragment_id,start_ms,end_ms,note,created_at,updated_at)
                VALUES (?,?,2000,2500,'求和 %_ 复习',NOW(),NOW()),(?,?,2000,2700,'求和 %_ 练习',NOW(),NOW())
                """, owner.id(), id, owner.id(), id);
        var combined = http.postForEntity(unified, request, JsonNode.class);
        assertThat(combined.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(combined.getHeaders().getCacheControl()).isEqualTo("no-store");
        var merged = combined.getBody().path("items");
        assertThat(merged).hasSize(3);
        assertThat(merged.at("/0/match/startMs").asLong()).isEqualTo(2000);
        assertThat(merged.at("/0/match/endMs").asLong()).isEqualTo(2500);
        assertThat(merged.at("/0/evidence")).hasSize(3);
        assertThat(merged.at("/0/evidence/0/channel").asText()).isEqualTo("NOTES");
        assertThat(merged.at("/0/evidence/0/segmentId").asLong()).isPositive();
        assertThat(merged.at("/0/evidence/1/match/endMs").asLong()).isEqualTo(2700);
        assertThat(merged.at("/0/evidence/2/match/sourceKind").asText()).isEqualTo("OCR");
        assertThat(merged.at("/0/evidence/2/match").hasNonNull("endMs")).isFalse();
        assertThat(merged.at("/0/score").asDouble()).isCloseTo(1.0 / 61 + 1.0 / 62, within(1e-10));
        if (!clipEnabled()) assertThat(combined.getBody().at("/unavailable/IMAGES").asText()).isEqualTo("IMAGE_SEARCH_DISABLED");
        assertThat(http.postForEntity(unified + "?perVideo=10", request, JsonNode.class).getBody().path("items")).hasSize(4);
        assertThat(http.postForEntity(unified + "?perVideo=11", request, JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.postForEntity(unified, new HttpEntity<>(query, headers(other.token())), JsonNode.class)
                .getBody().path("items")).isEmpty();
        assertThat(http.postForEntity(unified, new HttpEntity<>(Map.of("query", "求和", "keyword", "找不到"),
                headers(owner.token())), JsonNode.class).getBody().path("items")).isEmpty();
        for (var filter : List.of("author", "keyword", "category", "toDate")) {
            String value = switch (filter) { case "category" -> "LEARNING"; case "toDate" -> "2000-01-01"; default -> "_%"; };
            assertThat(http.postForEntity(url, new HttpEntity<>(Map.of("query","求和", filter,value), headers(owner.token())),
                    JsonNode.class).getBody().path("items")).isEmpty();
        }
        jdbc.update("DELETE FROM fragments WHERE id=?", id);
        assertThat(http.postForEntity(unified, request, JsonNode.class).getBody().path("items")).isEmpty();
        assertThat(http.postForEntity(url, request, JsonNode.class).getBody().path("items")).isEmpty();
    }

    private ResponseEntity<JsonNode> visual(String token, long id, String suffix) {
        return http.exchange("/api/v1/visual/" + id + suffix, suffix.startsWith("/") ? HttpMethod.POST : HttpMethod.GET,
                new HttpEntity<>(headers(token)), JsonNode.class);
    }

    @Test void frameNotesAlignEvidenceWithoutBorrowingCaptionsNeighboursOrOtherOwners() {
        var user = login();
        var stranger = login();
        long id = submit(user.token());
        jdbc.update("""
            INSERT INTO visual_jobs (user_id,fragment_id,source_sha256,status,due_at,created_at,updated_at)
            VALUES (?,?,REPEAT('a',64),'READY',NOW(),NOW(),NOW())
            """, user.id(), id);
        String screen = "标题\n1. 点击数据选项卡\n  =SUM(A1:A9)\nprint(12345)\n\n未识别";
        for (long at : new long[]{0, 1000, 2000, 3000}) {
            jdbc.update("""
                INSERT INTO fragment_visual_frames
                (fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence,
                 caption_status,caption_text,caption_model)
                VALUES (?,?,?,REPEAT('a',64),'test-bucket','fixture',REPEAT('b',64),64,'OK',?,JSON_OBJECT(),
                        'OK','点击不存在的菜单','test')
                """, id, user.id(), at, at == 3000 ? "标题" : screen);
        }
        jdbc.update("""
            INSERT INTO fragment_sentences(fragment_id,user_id,ordinal,paragraph_id,sentence_id,start_ms,end_ms,content)
            VALUES (?,?,0,'p',0,0,1000,'第一句'),(?,?,1,'p',1,1000,2000,REPEAT('新',801)),
                   (?,?,2,'p',2,900,1500,'重叠旧句')
            """, id, user.id(), id, user.id(), id, user.id());
        jdbc.update("""
            INSERT INTO fragment_key_points(fragment_id,user_id,ordinal,sentence_id,start_ms,end_ms,content)
            VALUES (?,?,0,0,0,2000,'计算合计')
            """, id, user.id());
        assertThat(visual(stranger.token(), id, "?includeNotes=true&userId=" + user.id()).getStatusCode())
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(visual(user.token(), id, "").getBody().at("/frames/0").hasNonNull("studyNote")).isFalse();
        var first = visual(user.token(), id, "?includeNotes=true&limit=1");
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(first.getBody().path("nextAfterMs").asLong(-1)).isZero();
        var note = first.getBody().at("/frames/0/studyNote");
        assertThat(note.at("/cues/0/sourceKind").asText()).isEqualTo("KEY_POINT");
        assertThat(note.at("/cues/1/text").asText()).isEqualTo("第一句");
        assertThat(note.at("/snippets/0/kind").asText()).isEqualTo("ACTION");
        assertThat(note.at("/snippets/1/kind").asText()).isEqualTo("FORMULA");
        assertThat(note.at("/snippets/1/text").asText()).isEqualTo("  =SUM(A1:A9)");
        assertThat(note.at("/snippets/2/line").asInt()).isEqualTo(4);
        assertThat(note.at("/snippets/2/kind").asText()).isEqualTo("CODE");
        assertThat(note.toString()).doesNotContain("不存在的菜单");
        var more = visual(user.token(), id, "?includeNotes=true&afterMs=0").getBody().path("frames");
        var cue = more.at("/0/studyNote/cues/1");
        assertThat(cue.path("sourceKind").asText()).isEqualTo("TRANSCRIPT");
        assertThat(cue.path("ordinal").asInt()).isEqualTo(1);
        assertThat(cue.path("startMs").asLong()).isEqualTo(1000);
        assertThat(cue.path("truncated").asBoolean()).isTrue();
        assertThat(cue.path("text").asText()).isEqualTo("新".repeat(800));
        assertThat(more.at("/1/studyNote/cues")).isEmpty();
        assertThat(more.at("/1/studyNote/snippets")).hasSize(3);
        assertThat(more.get(2).hasNonNull("studyNote")).isFalse();
    }

    @Test void visualPagesAreOwnerScopedAndSurviveMissingImageSignatures() {
        var owner = login();
        var stranger = login();
        long id = submit(owner.token());
        String path = "/api/v1/visual/" + id;
        assertThat(http.getForEntity(path, String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(visual(owner.token(), id, "").getBody().path("status").asText()).isEqualTo("NOT_STARTED");
        assertThat(visual(owner.token(), id, "/start").getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(visual(owner.token(), id, "?limit=21").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(visual(owner.token(), id, "?afterMs=-2").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        jdbc.update("""
            INSERT INTO visual_jobs (user_id,fragment_id,source_sha256,status,due_at,created_at,updated_at)
            VALUES (?,?,REPEAT('a',64),'READY',NOW(),NOW(),NOW())
            """, owner.id(), id);
        String key = "users/" + owner.id() + "/fragments/" + id + "/frame/" + "b".repeat(64);
        for (long at : new long[]{2000, 0}) jdbc.update("""
            INSERT INTO fragment_visual_frames
            (fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence)
            VALUES (?,?,?,REPEAT('a',64),'test-bucket',?,REPEAT('b',64),64,'OK',?,JSON_OBJECT())
            """, id, owner.id(), at, key, "原文" + at);
        jdbc.update("""
            UPDATE fragment_visual_frames SET caption_status='OK', caption_model='fixture:v1',
                caption_text='A plot with a blue line.' WHERE user_id=? AND fragment_id=? AND at_ms=2000
            """, owner.id(), id);
        assertThat(visual(stranger.token(), id, "?userId=" + owner.id()).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(visual(stranger.token(), id, "/cancel").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        verifyNoInteractions(storage);
        when(storage.signedFrame(owner.id(), id, "test-bucket", key))
                .thenReturn(new SignedMediaUrl(URI.create("https://example.invalid/image"), Instant.now().plusSeconds(60)))
                .thenThrow(new OssStorageFailure(OssStorageFailure.Code.UNAVAILABLE, true));
        var first = visual(owner.token(), id, "?limit=1");
        assertThat(first.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(first.getBody().path("nextAfterMs").asLong(-1)).isZero();
        assertThat(first.getBody().at("/frames/0").hasNonNull("caption")).isFalse();
        assertThat(first.getBody().at("/frames/0/image/url").asText()).isEqualTo("https://example.invalid/image");
        assertThat(first.getBody().toString()).doesNotContain("objectKey", "bucket", "sha256");
        var last = visual(owner.token(), id, "?afterMs=0&limit=1").getBody();
        assertThat(last.at("/frames/0/ocrText").asText()).isEqualTo("原文2000");
        assertThat(last.at("/frames/0/caption/sourceKind").asText()).isEqualTo("MODEL_INFERENCE");
        assertThat(last.at("/frames/0/caption/text").asText()).isEqualTo("A plot with a blue line.");
        assertThat(last.at("/frames/0/caption/model").asText()).isEqualTo("fixture:v1");
        assertThat(last.at("/frames/0/image").isNull() || last.at("/frames/0/image").isMissingNode()).isTrue();
        assertThat(last.path("nextAfterMs").asLong(-1)).isEqualTo(-1);
        jdbc.update("UPDATE visual_jobs SET status='QUEUED' WHERE fragment_id=?", id);
        assertThat(visual(owner.token(), id, "/cancel").getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(visual(owner.token(), id, "/cancel").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        jdbc.update("DELETE FROM fragments WHERE id=?", id);
        assertThat(visual(owner.token(), id, "").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    private ResponseEntity<JsonNode> reference(String token, long id, String query) {
        return http.exchange("/api/v1/visual/" + id + "/reference" + query, HttpMethod.GET,
                new HttpEntity<>(headers(token)), JsonNode.class);
    }

    private void referenceFrames(Owner owner, long id, long... times) {
        jdbc.update("""
            INSERT INTO visual_jobs (user_id,fragment_id,source_sha256,status,due_at,created_at,updated_at)
            VALUES (?,?,REPEAT('a',64),'READY',NOW(),NOW(),NOW())
            """, owner.id(), id);
        for (long at : times) jdbc.update("""
            INSERT INTO fragment_visual_frames
            (fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status)
            VALUES (?,?,?,REPEAT('a',64),'test-bucket',?,REPEAT('b',64),64,'DISABLED')
            """, id, owner.id(), at, "users/" + owner.id() + "/fragments/" + id + "/frame/" + "b".repeat(64));
    }

    @Test void contextualFrameReferenceUsesOwnedIndexedNeighboursAndNeverStartsJobs() {
        var owner = login(); long id = submit(owner.token());
        referenceFrames(owner, id, 0, 2000, 14000, 30000);
        when(storage.signedFrame(anyLong(), anyLong(), anyString(), anyString()))
                .thenReturn(new SignedMediaUrl(URI.create("https://example.invalid/frame"), Instant.now().plusSeconds(60)));
        long before = jdbc.queryForObject("SELECT COUNT(*) FROM visual_jobs", Long.class);
        long vectorJobs = jdbc.queryForObject("SELECT COUNT(*) FROM visual_embedding_backfills", Long.class);
        var point = reference(owner.token(), id, "?startMs=1000");
        assertThat(point.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(point.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(point.getBody().path("purpose").asText()).isEqualTo("CONTEXT_ONLY");
        assertThat(point.getBody().path("relation").asText()).isEqualTo("NEARBY");
        assertThat(point.getBody().path("distanceMs").asLong()).isEqualTo(1000);
        assertThat(point.getBody().at("/frame/atMs").asLong(-1)).isZero();
        assertThat(point.getBody().at("/frame/image/url").asText()).isEqualTo("https://example.invalid/frame");
        assertThat(point.getBody().toString()).doesNotContain("objectKey", "bucket", "ocrText", "caption");
        var interval = reference(owner.token(), id, "?startMs=1001&endMs=3000").getBody();
        assertThat(interval.path("relation").asText()).isEqualTo("IN_INTERVAL");
        assertThat(interval.at("/frame/atMs").asLong()).isEqualTo(2000);
        var boundary = reference(owner.token(), id, "?startMs=1000&endMs=2000").getBody();
        assertThat(boundary.path("relation").asText()).isEqualTo("NEARBY");
        assertThat(boundary.path("distanceMs").asLong()).isEqualTo(1);
        var exact = reference(owner.token(), id, "?startMs=14000").getBody();
        assertThat(exact.path("relation").asText()).isEqualTo("EXACT");
        var far = reference(owner.token(), id, "?startMs=40001").getBody();
        assertThat(far.path("relation").asText()).isEqualTo("UNAVAILABLE");
        assertThat(far.hasNonNull("frame")).isFalse(); assertThat(far.hasNonNull("distanceMs")).isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visual_jobs", Long.class)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visual_embedding_backfills", Long.class)).isEqualTo(vectorJobs);
    }

    @Test void contextualFrameReferenceRejectsInvalidRangesForeignOwnersAndDeletedResources() {
        var owner = login(); var stranger = login(); long id = submit(owner.token());
        referenceFrames(owner, id, 1000);
        assertThat(http.getForEntity("/api/v1/visual/" + id + "/reference?startMs=0", String.class).getStatusCode())
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(reference(stranger.token(), id, "?startMs=0&userId=" + owner.id()).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        for (String query : List.of("", "?startMs=-1", "?startMs=2&endMs=2", "?startMs=2&endMs=1",
                "?startMs=9223372036854775808", "?startMs=1.5"))
            assertThat(reference(owner.token(), id, query).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        verifyNoInteractions(storage);
        long other = submit(owner.token());
        assertThat(reference(owner.token(), other, "?startMs=1000").getBody().path("relation").asText()).isEqualTo("UNAVAILABLE");
        jdbc.update("DELETE FROM fragments WHERE id=?", id);
        assertThat(reference(owner.token(), id, "?startMs=0").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test void contextualFrameReferenceHandlesLongTimeLimitsAndUnavailableSignature() {
        var owner = login(); long id = submit(owner.token());
        referenceFrames(owner, id, Long.MAX_VALUE - 1);
        when(storage.signedFrame(anyLong(), anyLong(), anyString(), anyString()))
                .thenThrow(new OssStorageFailure(OssStorageFailure.Code.UNAVAILABLE, true));
        var body = reference(owner.token(), id, "?startMs=" + Long.MAX_VALUE).getBody();
        assertThat(body.path("relation").asText()).isEqualTo("NEARBY");
        assertThat(body.path("distanceMs").asLong()).isEqualTo(1);
        assertThat(body.at("/frame/atMs").asLong()).isEqualTo(Long.MAX_VALUE - 1);
        assertThat(body.at("/frame").hasNonNull("image")).isFalse();
    }

    @Test void returnsVideoAndCoverWithServerExpiryAndNoStore() {
        var owner = login(); long fragment = submit(owner.token()); seed(owner.id(), fragment, MediaKind.VIDEO); seed(owner.id(), fragment, MediaKind.COVER);
        for (var kind : MediaKind.values()) {
            var result = get(owner.token(), fragment, "kind=" + kind + "&ttl=43200&userId=999");
            assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK); assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");
            var body = result.getBody(); assertThat(body.path("kind").asText()).isEqualTo(kind.name());
            assertThat(body.path("sizeBytes").asLong()).isEqualTo(3);
            assertThat(Instant.parse(body.path("expiresAt").asText())).isBetween(Instant.now().plusSeconds(290), Instant.now().plusSeconds(301));
            assertThat(body.has("objectKey")).isFalse(); assertThat(body.has("sourceUrl")).isFalse();
            verify(storage).signedGet(eq(owner.id()), eq(fragment), eq(kind), anyString());
        }
        verify(storage, never()).signedGetForTranscription(anyLong(), anyLong(), anyString(), any());
    }
    @Test void hidesForeignAndMissingMediaAndRequiresAuthentication() {
        var owner = login(); var other = login(); long fragment = submit(owner.token()); seed(owner.id(), fragment, MediaKind.VIDEO);
        assertThat(http.getForEntity("/api/v1/fragments/" + fragment + "/media", String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        var foreign = get(other.token(), fragment, "userId=" + owner.id());
        var missing = get(other.token(), Long.MAX_VALUE, "");
        assertThat(foreign.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND); assertThat(missing.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(foreign.getBody().path("code").asText()).isEqualTo(missing.getBody().path("code").asText()).isEqualTo("MEDIA_NOT_FOUND");
        assertThat(get(owner.token(), fragment, "kind=COVER").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(get(owner.token(), fragment, "kind=OTHER").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST); verifyNoInteractions(storage);
    }
    @Test void mapsProviderFailuresWithoutExposingSignedAddressesOrDetails() {
        var owner = login(); long fragment = submit(owner.token()); seed(owner.id(), fragment, MediaKind.VIDEO);
        doThrow(new OssStorageFailure(OssStorageFailure.Code.ACCESS_DENIED, false)).when(storage).signedGet(anyLong(), anyLong(), any(), anyString());
        var result = get(owner.token(), fragment, ""); assertThat(result.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(result.getBody().path("code").asText()).isEqualTo("MEDIA_UNAVAILABLE"); assertThat(result.getBody().has("url")).isFalse();
    }
    @Test
    @EnabledIfEnvironmentVariable(named = "PLAYBACK_TEST_ENABLED", matches = "true")
    void realApiReturnsPrivateOssUrlSupportingRange() throws Exception {
        var owner = cloudOwner(); long fragment = submit(owner.token());
        var properties = new OssProperties(true, System.getenv("OSS_BUCKET"), System.getenv("OSS_ENDPOINT"), 5 * 1024 * 1024, 1048576, Duration.ofMinutes(5));
        var credentials = new AliyunCredentialsProperties(System.getenv("ALIBABA_CLOUD_ACCESS_KEY_ID"), System.getenv("ALIBABA_CLOUD_ACCESS_KEY_SECRET"), System.getenv("ALIBABA_CLOUD_SECURITY_TOKEN"));
        var client = new OssConfiguration().ossClient(properties, credentials); var real = new OssMediaStorage(client, properties, Clock.systemUTC());
        StoredMedia uploaded = null;
        try {
            real.verifyPrivateBucket(); Path fixture = Path.of(System.getenv("PLAYBACK_TEST_MEDIA_PATH"));
            assertThat(Files.size(fixture)).isBetween(16L, 5L * 1024 * 1024);
            // A synthetic WAV validates private byte delivery; Android video decoding is a separate player test.
            uploaded = real.put(owner.id(), fragment, MediaKind.VIDEO, fixture, "application/octet-stream");
            media.insert(new StoredMediaRecord(fragment, owner.id(), MediaKind.VIDEO, uploaded.bucket(), uploaded.key(), uploaded.sizeBytes(), uploaded.sha256(), uploaded.contentType()));
            doAnswer(invocation -> real.signedGet(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2), invocation.getArgument(3)))
                    .when(storage).signedGet(anyLong(), anyLong(), any(), anyString());
            var response = get(owner.token(), fragment, ""); assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            var signed = URI.create(response.getBody().path("url").asText());
            assertThat(signed.getScheme()).isEqualTo("https"); assertThat(signed.getHost()).isEqualTo(properties.bucket() + "." + URI.create(properties.normalizedEndpoint()).getHost());
            var network = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
            var range = network.send(HttpRequest.newBuilder(signed).timeout(Duration.ofSeconds(30)).header("Range", "bytes=0-15").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
            assertThat(range.statusCode()).isEqualTo(206); assertThat(range.body()).hasSize(16);
            try (var input = Files.newInputStream(fixture)) { assertThat(range.body()).containsExactly(input.readNBytes(16)); }
            var unsigned = URI.create(signed.getScheme() + "://" + signed.getHost() + signed.getRawPath());
            var denied = network.send(HttpRequest.newBuilder(unsigned).timeout(Duration.ofSeconds(30)).GET().build(), HttpResponse.BodyHandlers.discarding());
            assertThat(denied.statusCode()).isEqualTo(403);
            assertThat(get(login().token(), fragment, "").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            System.out.println("Real media API: authenticated ownership, 5-minute V4 signature, 206 byte range and unsigned 403 verified.");
        } finally {
            try { if (uploaded != null) real.delete(owner.id(), fragment, MediaKind.VIDEO, uploaded.key()); }
            finally { client.shutdown(); }
        }
    }

    record Owner(long id, String token) { }
    private Owner cloudOwner() {
        var user = new UserAccount();
        user.setId(System.currentTimeMillis() * 1000 + java.util.concurrent.ThreadLocalRandom.current().nextInt(1000));
        String name = "oss_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        user.setUsername(name); user.setUsernameNormalized(name); user.setPasswordHash(passwords.encode("Integration-password-123"));
        users.insert(user); owned.add(user.getId());
        var response = http.postForEntity("/api/v1/auth/login", Map.of("username", name, "password", "Integration-password-123"), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return new Owner(user.getId(), response.getBody().path("accessToken").asText());
    }
    private Owner login() {
        var credentials = Map.of("username", "play_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16), "password", "Integration-password-123");
        var registered = http.postForEntity("/api/v1/auth/register", credentials, JsonNode.class); assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = registered.getBody().path("id").asLong(); owned.add(id);
        var response = http.postForEntity("/api/v1/auth/login", credentials, JsonNode.class); assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return new Owner(id, response.getBody().path("accessToken").asText());
    }
    private long submit(String token) {
        var headers = headers(token); headers.set("Idempotency-Key", UUID.randomUUID().toString());
        var response = http.postForEntity("/api/v1/fragments", new HttpEntity<>(Map.of("shareText", "https://b23.tv/" + UUID.randomUUID() + "/"), headers), SubmissionResponse.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED); return response.getBody().fragmentId();
    }
    private void seed(long owner, long fragment, MediaKind kind) {
        String hash = "a".repeat(64), bucket = liveEnabled() ? System.getenv("OSS_BUCKET") : "test-bucket";
        media.insert(new StoredMediaRecord(fragment, owner, kind, bucket, "users/" + owner + "/fragments/" + fragment + "/" + kind.segment() + "/" + hash, 3, hash, kind == MediaKind.VIDEO ? "video/mp4" : "image/png"));
    }
    private HttpHeaders headers(String token) { var headers = new HttpHeaders(); headers.setBearerAuth(token); headers.setContentType(MediaType.APPLICATION_JSON); return headers; }
    private ResponseEntity<JsonNode> get(String token, long fragment, String query) { return http.exchange("/api/v1/fragments/" + fragment + "/media?" + query, HttpMethod.GET, new HttpEntity<>(headers(token)), JsonNode.class); }
}

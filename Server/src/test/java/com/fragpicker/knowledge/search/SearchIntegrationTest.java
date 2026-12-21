package com.fragpicker.knowledge.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.KnowledgeResultMapper;
import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import com.fragpicker.knowledge.index.*;
import com.fragpicker.integration.tingwu.TingwuResult;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import java.time.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named = "DB_TEST_URL", matches = ".+")
class SearchIntegrationTest {
    private static final String SCHEMA = "fragpicker_search_" + UUID.randomUUID().toString().replace("-", "");
    @Autowired com.fragpicker.knowledge.tool.HistoryToolFactory tools;
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired IndexStore indexes;
    @Autowired SearchMapper data;
    @Autowired @Lazy LocalEmbeddingService model;
    @Autowired ObjectMapper json;
    private final List<Long> owned = new ArrayList<>();
    @DynamicPropertySource static void database(DynamicPropertyRegistry registry) {
        try (var connection = java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"), System.getenv("DB_TEST_USERNAME"), System.getenv("DB_TEST_PASSWORD")); var statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + SCHEMA + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        } catch (java.sql.SQLException invalid) { throw new IllegalStateException("Cannot create search test schema", invalid); }
        String original = System.getenv("DB_TEST_URL"); int query = original.indexOf('?'); String address = query < 0 ? original : original.substring(0, query);
        registry.add("spring.datasource.url", () -> address.substring(0, address.lastIndexOf('/') + 1) + SCHEMA + (query < 0 ? "" : original.substring(query)));
        registry.add("spring.datasource.username", () -> System.getenv("DB_TEST_USERNAME")); registry.add("spring.datasource.password", () -> System.getenv("DB_TEST_PASSWORD"));
        registry.add("fragpicker.knowledge.index.enabled", () -> false); registry.add("fragpicker.integrations.chat.enabled", () -> false);
    }
    @AfterAll static void drop() throws Exception {
        try (var connection = java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"), System.getenv("DB_TEST_USERNAME"), System.getenv("DB_TEST_PASSWORD")); var statement = connection.createStatement()) { statement.execute("DROP DATABASE IF EXISTS " + SCHEMA); }
    }
    @AfterEach void clean() { for (long id : owned) jdbc.update("DELETE FROM users WHERE id = ?", id); }
    @Test void realHttpAndOnnxFindsDerivativeWithoutLiteralOverlapAndReturnsOwnedMediaCards() {
        var owner = login(); var foreign = login();
        var math = pending(owner, "数学课程：导数的定义和计算。通过切线斜率与极限理解微分，讲解求导公式和函数单调性。", "数学入门", "数学老师", "LEARNING");
        pending(owner, "家常菜教程：番茄炒鸡蛋的做法，食材准备、油温控制和调味步骤。", "菜谱", "厨房老师", "LIFESTYLE");
        pending(foreign, "数学课程：导数的定义和计算。通过切线斜率与极限理解微分，讲解求导公式和函数单调性。", "别人的数学资料", "数学老师", "LEARNING");
        jdbc.update("UPDATE fragment_knowledge SET display_title='变化率入门', introduction='了解变化率。' WHERE fragment_id=?", math.fragmentId());
        var worker = new IndexWorker(indexes, model); for (int i = 0; i < 3; i++) assertThat(worker.runOnce()).isTrue();
        for (String kind : List.of("VIDEO", "COVER")) jdbc.update("INSERT INTO fragment_stored_media (fragment_id, user_id, kind, bucket, object_key, size_bytes, sha256, content_type, stored_at) VALUES (?, ?, ?, 'test-private', ?, 10, REPEAT('a', 64), ?, UTC_TIMESTAMP(3))", math.fragmentId(), owner.id(), kind, "test-only/" + kind, kind.equals("VIDEO") ? "video/mp4" : "image/jpeg");
        var response = post(owner, Map.of("query", "我想学习函数在某一点的瞬时变化率，找之前保存的数学学习资源", "limit", 5, "userId", foreign.id()));
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK); assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        var items = response.getBody().path("items"); assertThat(items.isEmpty()).isFalse();
        var first = items.get(0); assertThat(first.path("fragmentId").asLong()).isEqualTo(math.fragmentId()); assertThat(first.path("literalMatch").asBoolean()).isFalse();
        assertThat(first.path("semanticScore").asDouble()).isGreaterThan(.4); assertThat(first.path("summary").asText()).contains("导数"); assertThat(first.path("categories").get(0).asText()).isEqualTo("LEARNING");
        assertThat(first.path("title").asText()).isEqualTo("变化率入门");
        assertThat(first.path("introduction").asText()).isEqualTo("了解变化率。");
        assertThat(first.path("summary").asText()).contains("函数单调性");
        assertThat(first.path("videoMediaPath").asText()).isEqualTo("/api/v1/fragments/" + math.fragmentId() + "/media?kind=VIDEO");
        assertThat(first.path("coverMediaPath").asText()).endsWith("kind=COVER"); assertThat(items.toString()).doesNotContain("别人的", "object_key", "test-only", "embedding", "video_url");
        System.out.println("Real HTTP + MySQL + ONNX semantic search: rate-of-change query returns owned derivative card; foreign owner excluded.");
    }
    @Test void combinesInclusiveDateCategoryAuthorAndLiteralKeywordFiltersWithoutWildcards() {
        var owner = login(); var kept = pending(owner, "数学导数资料，独有线索包含%_符号", "导数教程", "王老师", "LEARNING"); ready(kept, 1, "独有线索包含%_符号");
        jdbc.update("UPDATE fragments SET business_date = '2026-10-06' WHERE id = ?", kept.fragmentId());
        var other = pending(owner, "导数资料", "导数教程", "李老师", "TECHNOLOGY"); ready(other, 1, "导数资料"); jdbc.update("UPDATE fragments SET business_date = '2026-10-05' WHERE id = ?", other.fragmentId());
        var filters = Map.of("query", "线索", "fromDate", "2026-10-06", "toDate", "2026-10-06", "category", "LEARNING", "author", "王", "keyword", "%_", "limit", 10);
        var result = post(owner, filters); assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK); assertThat(result.getBody().path("items")).hasSize(1);
        var match = result.getBody().path("items").get(0).path("match"); assertThat(match.path("sourceKind").asText()).isEqualTo("TRANSCRIPT"); assertThat(match.path("startMs").asLong()).isEqualTo(1000); assertThat(match.path("endMs").asLong()).isEqualTo(2000);
        assertThat(post(owner, Map.of("query", "导数", "keyword", "not-present")).getBody().path("items")).isEmpty();
        assertThat(post(owner, Map.of("query", "导数", "category", "ART")).getBody().path("items")).isEmpty();
        assertThat(post(owner, Map.of("query", "导数", "author", "%")).getBody().path("items")).isEmpty();
    }
    @Test void intentScopeAppliesBeforeLimitAndTracksChangesAcrossHybridSearches() {
        var owner = login();
        var foreign = login();
        var first = pending(owner, "求导", "基础", "甲", "LEARNING");
        ready(first, 1, "求导方法");
        var second = pending(owner, "求导", "拓展", "乙", "LEARNING");
        ready(second, 1, "求导方法");
        var hidden = pending(foreign, "求导", "其他", "丙", "LEARNING");
        ready(hidden, 1, "求导方法");
        String insert = "INSERT INTO collection_intents(user_id,fragment_id,kind,custom_label,updated_at) VALUES (?,?,?,?,NOW())";
        jdbc.update(insert, owner.id(), first.fragmentId(), "EXAM", null);
        jdbc.update(insert, owner.id(), second.fragmentId(), "CUSTOM", "期末%_计划");
        jdbc.update(insert, foreign.id(), hidden.fragmentId(), "CUSTOM", "期末%_计划");
        assertThat(post(owner, Map.of("query","求导","intentKind","EXAM","limit",1))
                .getBody().at("/items/0/fragmentId").asLong()).isEqualTo(first.fragmentId());
        for (var invalid : List.of(Map.of("intentKind","UNKNOWN"), Map.of("intentKeyword"," "),
                Map.of("intentKeyword","学".repeat(81)), Map.of("intentKind","EXAM","intentKeyword","学"))) {
            var body = new java.util.HashMap<>(invalid);
            body.put("query","求导");
            assertThat(post(owner, body).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        var headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        String url = "/api/v1/search/unified";
        var filter = new HttpEntity<>(Map.of("query","求导","intentKeyword"," %_ ","userId",foreign.id()), headers);
        var result = http.postForEntity(url, filter, JsonNode.class).getBody();
        assertThat(result.path("items")).hasSize(1);
        assertThat(result.at("/items/0/fragmentId").asLong()).isEqualTo(second.fragmentId());
        assertThat(result.toString()).doesNotContain("期末%_计划");
        jdbc.update("UPDATE collection_intents SET kind='NONE', custom_label=NULL, revision=revision+1 WHERE fragment_id=?", second.fragmentId());
        assertThat(http.postForEntity(url, filter, JsonNode.class).getBody().path("items")).isEmpty();
        var none = Map.of("query","求导","intentKind","NONE");
        assertThat(post(owner, none).getBody().at("/items/0/fragmentId").asLong()).isEqualTo(second.fragmentId());
        jdbc.update("DELETE FROM collection_intents WHERE fragment_id=?", first.fragmentId());
        assertThat(post(owner, none).getBody().path("items")).hasSize(2);
    }

    @Test void scansAllKeysetPagesGroupsVideosAndKeepsOnlyMatchingModelAndReadyState() {
        var owner = login(); var many = pending(owner, "数学", "长视频", "老师", "LEARNING"); ready(many, 270, "导数正文");
        var next = pending(owner, "数学", "短视频", "老师", "LEARNING"); ready(next, 1, "导数正文");
        var hidden = pending(owner, "数学", "未完成", "老师", "LEARNING"); ready(hidden, 1, "导数正文"); jdbc.update("UPDATE fragments SET status = 'INDEXING' WHERE id = ?", hidden.fragmentId());
        var old = pending(owner, "数学", "过期模型", "老师", "LEARNING"); ready(old, 1, "导数正文"); jdbc.update("UPDATE fragment_indexes SET model_id = 'old-model' WHERE fragment_id = ?", old.fragmentId());
        var scope = new SearchScope(owner.id(), "导数", null, null, null, null, null, 20);
        assertThat(data.countChunks(scope, LocalEmbeddingService.MODEL_ID, UnicodeChunker.VERSION)).isEqualTo(271);
        var first = data.page(scope, LocalEmbeddingService.MODEL_ID, UnicodeChunker.VERSION, 0, -1, 256); assertThat(first).hasSize(256);
        var second = data.page(scope, LocalEmbeddingService.MODEL_ID, UnicodeChunker.VERSION, first.getLast().fragmentId(), first.getLast().ordinal(), 256); assertThat(second).hasSize(15); assertThat(second.getLast().fragmentId()).isEqualTo(next.fragmentId());
        var response = post(owner, Map.of("query", "导数", "limit", 20)); assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().path("items")).hasSize(2); assertThat(response.getBody().path("scannedChunks").asInt()).isEqualTo(271);
        var limited = new SearchService(data, model, new SearchProperties(100, Duration.ofSeconds(15), .4, .1), json);
        assertThatThrownBy(() -> limited.search(owner.id(), new SearchRequest("导数", null, null, null, null, null, 10))).isInstanceOf(com.fragpicker.common.api.ApiException.class)
                .satisfies(e -> assertThat(((com.fragpicker.common.api.ApiException) e).code()).isEqualTo("SEARCH_SCOPE_TOO_LARGE"));
    }
    @Test void requiresLoginValidatesInputsAndDoesNotReturnForeignData() {
        assertThat(http.postForEntity("/api/v1/fragments/search", Map.of("query", "导数"), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        var owner = login(); var stranger = login(); var item = pending(owner, "资料", "机密资料", "作者", "LEARNING"); ready(item, 1, "机密");
        assertThat(post(stranger, Map.of("query", "机密", "userId", owner.id())).getBody().path("items")).isEmpty();
        assertThat(post(stranger, Map.of("query", "机密", "userId", owner.id())).getBody().path("scannedChunks").asInt()).isZero();
        for (Map<String, ?> body : List.of(Map.of("query", ""), Map.of("query", "导数", "limit", 21), Map.of("query", "导数", "fromDate", "2026-10-07", "toDate", "2026-10-06"), Map.of("query", "导数", "category", "UNKNOWN")))
            assertThat(post(owner, body).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
    @Test void mixesOldAndNewWindowsWithoutAcceptingUnknownVersionsOrRewritingHistory() {
        var owner = login();
        var old = pending(owner, "数学", "旧课程", "甲", "LEARNING");
        ready(old, 1, "导数");
        var fresh = pending(owner, "数学", "新课程", "乙", "LEARNING");
        ready(fresh, 1, "导数");
        var unknown = pending(owner, "数学", "未兼容", "丙", "LEARNING");
        ready(unknown, 1, "导数");
        jdbc.update("UPDATE fragment_indexes SET chunker_version=? WHERE fragment_id=?", UnicodeChunker.LEGACY_VERSION, old.fragmentId());
        jdbc.update("UPDATE fragment_indexes SET chunker_version='future' WHERE fragment_id=?", unknown.fragmentId());
        var headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        var body = new HttpEntity<>(Map.of("query", "导数"), headers);
        String url = "/api/v1/search/segments?mode=HYBRID";
        for (String path : List.of("/api/v1/fragments/search", url)) {
            var result = http.postForEntity(path, body, JsonNode.class);
            assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
            var items = result.getBody().path("items");
            assertThat(items).hasSize(2);
            assertThat(items.toString()).contains("旧课程", "新课程").doesNotContain("未兼容");
        }
        assertThat(jdbc.queryForObject("SELECT chunker_version FROM fragment_indexes WHERE fragment_id=?",
                String.class, old.fragmentId())).isEqualTo(UnicodeChunker.LEGACY_VERSION);
        // Keep timestamp and count unchanged to prove that the Lucene cache keys include the version.
        jdbc.update("UPDATE fragment_index_chunks SET content='厨房' WHERE fragment_id=?", old.fragmentId());
        jdbc.update("UPDATE fragment_indexes SET chunker_version=? WHERE fragment_id=?", UnicodeChunker.VERSION, old.fragmentId());
        var changed = http.postForEntity(url, body, JsonNode.class).getBody().path("items");
        assertThat(changed).hasSize(1);
        assertThat(changed.get(0).path("fragmentId").asLong()).isEqualTo(fresh.fragmentId());
    }

    @Test void keywordFilterReadsOriginalTextAcrossChunkBoundaries() {
        var owner = login(); var item = pending(owner, "数学资料", "视频", "老师", "LEARNING");
        String keyword = "甲".repeat(63) + "乙";
        knowledge.insertSentence(item.fragmentId(), owner.id(), 0, new TingwuResult.Sentence("0", "0", 0, 1000, 2000, "导数" + "学".repeat(333) + keyword + "学".repeat(50)));
        assertThat(new IndexWorker(indexes, model).runOnce()).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragment_index_chunks WHERE fragment_id = ? AND LOCATE(?, content) > 0", Integer.class, item.fragmentId(), keyword)).isZero();
        var response = post(owner, Map.of("query", "导数", "keyword", keyword)); assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().path("items")).hasSize(1); assertThat(response.getBody().path("items").get(0).path("fragmentId").asLong()).isEqualTo(item.fragmentId());
    }
    @Test void refusesCorruptVectorWithoutExposingDataAndRecoversAfterIndexRepair() {
        var owner = login(); var item = pending(owner, "资料", "资料", "老师", "LEARNING"); ready(item, 1, "导数");
        jdbc.update("UPDATE fragment_index_chunks SET embedding = ? WHERE fragment_id = ?", new byte[2048], item.fragmentId());
        var invalid = post(owner, Map.of("query", "导数")); assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE); assertThat(invalid.getBody().path("code").asText()).isEqualTo("SEARCH_INDEX_INVALID");
        float[] unit = new float[512]; unit[0] = 1; jdbc.update("UPDATE fragment_index_chunks SET embedding = ? WHERE fragment_id = ?", VectorCodec.encode(unit), item.fragmentId());
        assertThat(post(owner, Map.of("query", "导数")).getStatusCode()).isEqualTo(HttpStatus.OK);
    }
    @Test void searchesDistinctTimedEvidenceAcrossPagesAndExcludesForeignVideos() {
        var user = login();
        var video = pending(user, "知识", "讲义", "甲", "LEARNING");
        ready(video, 261, "导数");
        long id = video.fragmentId();
        jdbc.update("UPDATE fragment_index_chunks SET start_ms = NULL, end_ms = NULL, source_kind = 'SUMMARY' WHERE fragment_id = ? AND ordinal < 255", id);
        long[] starts = {0, 1200, 1500, 6000, 10000, 14000};
        for (int i = 0; i < starts.length; i++) {
            jdbc.update("UPDATE fragment_index_chunks SET start_ms=?, end_ms=?, content=? WHERE fragment_id=? AND ordinal=?",
                    starts[i], starts[i] + 1000, "导数" + i, id, 255 + i);
        }
        var other = login();
        ready(pending(other, "知识", "其他用户", "乙", "LEARNING"), 1, "导数");
        var headers = new HttpHeaders();
        headers.setBearerAuth(user.token());
        var body = new HttpEntity<>(Map.of("query", "导数"), headers);
        String url = "/api/v1/search/segments";
        var response = http.postForEntity(url, body, JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).contains("no-store");
        var results = response.getBody().path("items");
        assertThat(results).hasSize(3);
        for (var row : results) assertThat(row.path("fragmentId").asLong()).isEqualTo(id);
        var match = results.get(0).path("match");
        assertThat(match.path("startMs").asLong()).isZero();
        assertThat(match.path("endMs").asLong()).isEqualTo(2200);
        assertThat(match.path("text").asText()).isEqualTo("导数0 导数1");
        assertThat(results.get(1).path("match").path("startMs").asLong()).isEqualTo(6000);
        assertThat(http.postForEntity(url + "?perVideo=10", body, JsonNode.class).getBody().path("items")).hasSize(4);
        assertThat(http.postForEntity(url + "?perVideo=11", body, JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.postForEntity(url, Map.of("query", "导数"), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(post(user, Map.of("query", "导数")).getBody().path("items")).hasSize(1);
    }

    @Test void hybridCombinesCjkAndVectorCandidatesAndRefreshesOwnerScopedIndex() {
        var owner = login();
        var stranger = login();
        var a = pending(owner, "数学", "微积分", "甲", "LEARNING");
        ready(a, 1, "导数的几何意义");
        var b = pending(owner, "求导", "函数", "乙", "LEARNING");
        ready(b, 1, "瞬时变化率");
        ready(pending(stranger, "秘密", "私有", "丙", "LEARNING"), 1, "导数几何");
        String query = "导数几何";
        jdbc.update("UPDATE fragment_index_chunks SET embedding=? WHERE fragment_id=?",
                VectorCodec.encode(model.embedQuery(query).vector()), b.fragmentId());
        var headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        String url = "/api/v1/search/segments?mode=HYBRID";
        var body = new HttpEntity<>(Map.of("query", query, "userId", stranger.id()), headers);
        var response = http.postForEntity(url, body, JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        var items = response.getBody().path("items");
        assertThat(items).hasSize(2);
        assertThat(items.get(0).path("fragmentId").asLong()).isEqualTo(b.fragmentId());
        assertThat(items.get(0).path("semanticScore").asDouble()).isGreaterThan(.99);
        assertThat(items.get(1).at("/match/text").asText()).isEqualTo("导数的几何意义");
        assertThat(http.postForEntity(url, body, JsonNode.class).getBody()).isEqualTo(response.getBody());
        var filtered = new HttpEntity<>(Map.of("query", query, "author", "甲"), headers);
        assertThat(http.postForEntity(url, filtered, JsonNode.class).getBody().path("items")).hasSize(1);
        jdbc.update("UPDATE fragment_index_chunks SET content='番茄炒蛋' WHERE fragment_id=?", a.fragmentId());
        jdbc.update("UPDATE fragment_indexes SET indexed_at=DATE_ADD(indexed_at, INTERVAL 1 SECOND) WHERE fragment_id=?", a.fragmentId());
        assertThat(http.postForEntity(url, filtered, JsonNode.class).getBody().path("items")).isEmpty();
        jdbc.update("DELETE FROM fragments WHERE id=?", b.fragmentId());
        assertThat(http.postForEntity(url, body, JsonNode.class).getBody().path("items")).isEmpty();
        headers.setBearerAuth(stranger.token());
        var own = http.postForEntity(url, new HttpEntity<>(Map.of("query", query), headers), JsonNode.class);
        assertThat(own.getBody().path("items")).hasSize(1);
        assertThat(own.getBody().at("/items/0/title").asText()).isEqualTo("私有");
    }

    @Test void hybridFindsRealBgeParaphraseBeyondFirstPageAndRejectsBrokenReplacement() {
        var owner = login();
        var noise = pending(owner, "食谱", "做菜", "甲", "LIFESTYLE");
        ready(noise, 270, "番茄炒蛋");
        String text = "导数是函数图像在某一点的切线斜率";
        var video = pending(owner, "高数", "微积分", "乙", "LEARNING");
        knowledge.insertSentence(video.fragmentId(), owner.id(), 0,
                new TingwuResult.Sentence("0", "0", 0, 3000, 5000, text));
        assertThat(new IndexWorker(indexes, model).runOnce()).isTrue();
        var headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        String url = "/api/v1/search/segments?mode=HYBRID";
        var body = new HttpEntity<>(Map.of("query", "瞬时变化率"), headers);
        var response = http.postForEntity(url, body, JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        var baseline = http.postForEntity("/api/v1/search/segments", body, JsonNode.class);
        float[] q = model.embedQuery("瞬时变化率").vector();
        float[] doc = model.embedDocument(text).vector();
        double cosine = 0;
        for (int i=0; i<q.length; i++) cosine += q[i]*doc[i];
        assertThat(baseline.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(cosine).isLessThan(.4);
        assertThat(baseline.getBody().path("items")).isEmpty();
        var hit = response.getBody().at("/items/0");
        assertThat(hit.at("/match/text").asText()).isEqualTo(text);
        assertThat(hit.at("/match/startMs").asLong()).isEqualTo(3000);
        assertThat(hit.path("literalMatch").asBoolean()).isFalse();
        assertThat(hit.path("semanticScore").asDouble()).isGreaterThan(.4);
        String unified = "/api/v1/search/unified";
        var result = http.postForEntity(unified, body, JsonNode.class).getBody();
        assertThat(result.at("/items/0/evidence/0/channel").asText()).isEqualTo("HYBRID");
        assertThat(result.at("/items/0/match/text").asText()).isEqualTo(text);
        var tool = tools.bind(new com.fragpicker.auth.CurrentUser(owner.id()));
        var call = dev.langchain4j.agent.tool.ToolExecutionRequest.builder().name("findKnowledgeSegments")
                .arguments("{\"query\":\"瞬时变化率\"}").build();
        String citation = "[资料" + video.fragmentId() + "#" + hit.at("/match/chunkOrdinal").asInt() + "]";
        assertThat(tool.execute(call)).contains(citation, text).doesNotContain("videoMediaPath", "embedding");
        assertThat(tool.resolve(citation).match().startMs()).isEqualTo(3000);
        var stranger = tools.bind(new com.fragpicker.auth.CurrentUser(login().id()));
        assertThat(stranger.execute(call)).doesNotContain(citation, text);
        assertThat(stranger.resolve(citation)).isNull();
        var broken = pending(owner, "损坏", "索引", "甲", "LEARNING");
        ready(broken, 1, "损坏的内容");
        jdbc.update("UPDATE fragment_index_chunks SET embedding=? WHERE fragment_id=?", new byte[2048], broken.fragmentId());
        var failure = http.postForEntity(url, body, JsonNode.class);
        assertThat(failure.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
        assertThat(failure.getBody().path("code").asText()).isEqualTo("SEARCH_INDEX_INVALID");
        var partial = http.postForEntity(unified, body, JsonNode.class).getBody();
        assertThat(partial.at("/unavailable/HYBRID").asText()).isEqualTo("SEARCH_INDEX_INVALID");
        assertThat(partial.path("items")).isEmpty();
        jdbc.update("DELETE FROM fragments WHERE id=?", broken.fragmentId());
        assertThat(http.postForEntity(url, body, JsonNode.class).getBody()).isEqualTo(response.getBody());
    }

    private ResponseEntity<JsonNode> compare(Account owner, long current, long previous) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        return http.postForEntity("/api/v1/similarities/" + current + "/compare/" + previous,
                new HttpEntity<>(headers), JsonNode.class);
    }

    @Test void comparesOwnedRealBgeEvidenceReversiblyWithoutCachingTextOrStaleInputs() {
        var owner = login();
        var other = login();
        var a = pending(owner, "求导", "高数", "甲", "LEARNING");
        String text = "导数是函数图像在某一点的切线斜率";
        knowledge.insertSentence(a.fragmentId(), owner.id(), 0,
                new TingwuResult.Sentence("0", "0", 0, 1000, 2000, text));
        assertThat(new IndexWorker(indexes, model).runOnce()).isTrue();
        var b = pending(owner, "数学", "入门", "乙", "LEARNING");
        knowledge.insertSentence(b.fragmentId(), owner.id(), 0,
                new TingwuResult.Sentence("0", "0", 0, 3000, 4000, text));
        assertThat(new IndexWorker(indexes, model).runOnce()).isTrue();
        long lo = a.fragmentId(), hi = b.fragmentId();
        assertThat(compare(other, hi, lo).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(compare(owner, hi, hi).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        for (long video : List.of(lo, hi)) {
            jdbc.update("""
                    INSERT INTO visual_jobs(user_id,fragment_id,source_sha256,status,due_at,created_at,updated_at)
                    VALUES (?,?,REPEAT('a',64),'READY',NOW(),NOW(),NOW())
                    """, owner.id(), video);
            int time = video == hi ? 500 : 0;
            for (String hash : List.of("a","3","5")) {
                jdbc.update("""
                        INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status)
                        VALUES (?,?,?,REPEAT(?,64),'test-bucket','private-key',REPEAT('b',64),64,'EMPTY')
                        """, video, owner.id(), time, hash);
                time += 1000;
            }
        }
        var response = compare(owner, hi, lo);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        var result = response.getBody();
        assertThat(result.path("relation").asText()).isEqualTo("SIMILAR_CONTENT");
        assertThat(result.path("frameScore").asDouble()).isEqualTo(1);
        assertThat(result.at("/framePairs/2/currentMs").asLong()).isEqualTo(2500);
        assertThat(result.at("/framePairs/2/referenceMs").asLong()).isEqualTo(2000);
        assertThat(result.path("knowledgeScore").asDouble()).isGreaterThan(.99);
        assertThat(result.at("/passages/0/current/startMs").asLong()).isEqualTo(3000);
        assertThat(result.at("/passages/0/reference/text").asText()).isEqualTo(text);
        assertThat(result.at("/passages/0/status").asText()).isEqualTo("IDENTICAL");
        assertThat(result.toString()).doesNotContain("embedding", "source_url", "sha256");
        String snapshot = "SELECT CONCAT(HEX(input_digest),analyzed_at) FROM fragment_similarities WHERE user_id=?";
        var stored = jdbc.queryForObject(snapshot, String.class, owner.id());
        assertThat(compare(owner, lo, hi).getBody().at("/passages/0/current/startMs").asLong()).isEqualTo(1000);
        assertThat(jdbc.queryForObject(snapshot, String.class, owner.id())).isEqualTo(stored);
        assertThat(jdbc.queryForObject("SELECT evidence FROM fragment_similarities WHERE user_id=?", String.class, owner.id()))
                .doesNotContain(text, "embedding");
        jdbc.update("UPDATE fragment_sentences SET content='今天来讲另一个完全不同的知识点' WHERE fragment_id=?", hi);
        assertThat(compare(owner, hi, lo).getBody().path("transcriptScore").asDouble()).isLessThan(.1);
        assertThat(jdbc.queryForObject(snapshot, String.class, owner.id())).isNotEqualTo(stored);
        var foreign = pending(other, "其他", "私有", "丙", "LEARNING");
        assertThat(compare(owner, hi, foreign.fragmentId()).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        var empty = pending(owner, "等待", "无数据", "丁", "LEARNING");
        assertThat(compare(owner, hi, empty.fragmentId()).getBody().path("relation").asText()).isEqualTo("INSUFFICIENT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragment_similarities WHERE user_id=?", Integer.class, owner.id())).isOne();
    }

    @Test void extractsCaseAndConditionThroughHttpAndReadOnlyChatWithRealBge() throws Exception {
        var owner = login();
        String base = "缓存可以减少重复查询数据库的次数";
        String added = "。如果商品库存经常变化，应该缩短缓存时间。例如：商品列表缓存。";
        var a = pending(owner, "缓存", "基础", "甲", "LEARNING");
        var b = pending(owner, "缓存", "进阶", "乙", "LEARNING");
        for (var video : List.of(a, b)) {
            String text = video.fragmentId() == a.fragmentId() ? base : base + added;
            knowledge.insertSentence(video.fragmentId(), owner.id(), 0,
                    new TingwuResult.Sentence("0","0",0,1000,2000,text));
            assertThat(new IndexWorker(indexes, model).runOnce()).isTrue();
        }
        var response = compare(owner, b.fragmentId(), a.fragmentId()).getBody();
        var hints = response.at("/passages/0/differences");
        assertThat(hints).hasSize(2);
        assertThat(hints.get(0).path("kind").asText()).isEqualTo("EXAMPLE");
        assertThat(hints.get(1).path("kind").asText()).isEqualTo("CONDITION");
        var tool = tools.bind(new com.fragpicker.auth.CurrentUser(owner.id()));
        var answer = json.readTree(tool.findSimilarKnowledge(b.fragmentId(), a.fragmentId()));
        assertThat(answer.at("/items/0/differences")).isEqualTo(hints);
        var card = tool.resolve(answer.at("/items/0/current/citation").asText());
        for (var hint : hints) assertThat(card.match().text()).contains(hint.path("quote").asText());
        assertThat(compare(owner, a.fragmentId(), b.fragmentId()).getBody().at("/passages/0/differences")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT evidence FROM fragment_similarities WHERE user_id=?", String.class, owner.id()))
                .doesNotContain("商品列表", "库存");
    }

    @Test void comparesAcrossLongTimelinesAndInvalidatesMissingVectors() {
        var owner = login();
        var a = pending(owner, "旧视频", "基础", "甲", "LEARNING");
        ready(a, 1, "旧案例");
        var b = pending(owner, "长视频", "进阶", "乙", "LEARNING");
        ready(b, 270, "补充案例");
        var result = compare(owner, b.fragmentId(), a.fragmentId()).getBody();
        assertThat(result.path("sampled").asBoolean()).isTrue();
        assertThat(result.path("passages")).hasSize(128);
        assertThat(result.at("/passages/0/current/ordinal").asInt(-1)).isZero();
        assertThat(result.at("/passages/127/current/ordinal").asInt()).isEqualTo(269);
        jdbc.update("UPDATE fragment_index_chunks SET embedding=? WHERE fragment_id=?", new byte[2048], a.fragmentId());
        var partial = compare(owner, b.fragmentId(), a.fragmentId()).getBody();
        assertThat(partial.path("invalidVectors").asBoolean()).isTrue();
        assertThat(partial.path("relation").asText()).isEqualTo("INSUFFICIENT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragment_similarities WHERE user_id=?", Integer.class, owner.id())).isZero();
    }

    @Autowired com.fragpicker.knowledge.similarity.DiscoveryService discovery;

    private ResponseEntity<JsonNode> discover(Account owner, long id, HttpMethod method, String query) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        return http.exchange("/api/v1/similarities/" + id + "/discovery" + query,
                method, new HttpEntity<>(headers), JsonNode.class);
    }

    private long share(Account owner, String suffix) {
        return submissions.submit(owner.id(), UUID.randomUUID().toString(),
                new SubmissionRequest("https://www.bilibili.com/video/BV1GJ411x7h7?" + suffix, null)).fragmentId();
    }

    @Test void discoversOwnedMatchesAndFencesCancellationReplayAndPagination() {
        var owner = login();
        var stranger = login();
        long a = share(owner,"a");
        long b = share(owner,"b");
        long source = share(owner,"source");
        share(stranger,"other");
        submissions.submit(owner.id(), UUID.randomUUID().toString(), new SubmissionRequest("https://b23.tv/none", null));
        assertThat(discover(owner, source, HttpMethod.GET, "").getBody().path("status").asText()).isEqualTo("NOT_STARTED");
        for (var method : List.of(HttpMethod.POST, HttpMethod.GET, HttpMethod.DELETE)) {
            assertThat(discover(stranger, source, method, "?generation=0").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        }
        var start = discover(owner, source, HttpMethod.POST, "?generation=0");
        assertThat(start.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(start.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(start.getBody().path("initialCount").asLong()).isEqualTo(3);
        assertThat(discovery.runOnce()).isTrue();
        var replay = discover(owner, source, HttpMethod.POST, "?generation=0").getBody();
        assertThat(replay.path("scanned").asLong()).isOne();
        assertThat(replay.at("/items/0/fragmentId").asLong()).isEqualTo(a);
        var stopped = discover(owner, source, HttpMethod.DELETE, "?generation=1").getBody();
        assertThat(stopped.path("status").asText()).isEqualTo("CANCELLED");
        assertThat(discovery.runOnce()).isFalse();
        var restart = discover(owner, source, HttpMethod.POST, "?generation=1").getBody();
        assertThat(restart.path("generation").asLong()).isEqualTo(2);
        assertThat(restart.path("items")).isEmpty();
        share(owner,"late");
        assertThat(discover(owner, source, HttpMethod.DELETE, "?generation=1").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(discover(owner, source, HttpMethod.POST, "?generation=0").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        for (int i=0; i<3; i++) assertThat(discovery.runOnce()).isTrue();
        assertThat(discovery.runOnce()).isFalse();
        var page = discover(owner, source, HttpMethod.GET, "?limit=1").getBody();
        assertThat(page.path("status").asText()).isEqualTo("COMPLETE");
        assertThat(page.path("scanned").asLong()).isEqualTo(3);
        assertThat(page.path("insufficient").asLong()).isOne();
        assertThat(page.at("/items/0/relation").asText()).isEqualTo("SAME_PLATFORM_RESOURCE");
        assertThat(page.path("nextAfter").asLong()).isEqualTo(a);
        assertThat(page.toString()).doesNotContain("userId","sha256","source_url","resourceKey");
        assertThat(discover(owner, source, HttpMethod.GET, "?after="+a).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(discover(owner, source, HttpMethod.GET, "?generation=1&after="+a).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(discover(owner, source, HttpMethod.GET, "?generation=2&after="+a)
                .getBody().at("/items/0/fragmentId").asLong()).isEqualTo(b);
        jdbc.update("DELETE FROM fragments WHERE user_id=? AND id=?", owner.id(), a);
        assertThat(discover(owner, source, HttpMethod.GET, "").getBody().path("items")).hasSize(1);
    }

    @Test void failedHitWriteRollsBackPairAndCursorAndRetriesWithoutDuplicates() {
        var owner = login();
        share(owner,"a");
        long id = share(owner,"b");
        discovery.start(owner.id(), id, 0);
        String trigger = "reject_hit_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE INSERT ON similarity_discovery_hits FOR EACH ROW "
                + "SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'");
        try {
            for (int i=1; i<=3; i++) {
                jdbc.update("UPDATE similarity_discovery SET due_at=NOW() WHERE user_id=?", owner.id());
                assertThat(discovery.runOnce()).isTrue();
                var state = discovery.get(owner.id(), id, null, 0, 20);
                assertThat(state.scanned()).isZero();
                assertThat(state.failures()).isEqualTo(i);
                assertThat(state.items()).isEmpty();
                assertThat(state.status()).isEqualTo(i==3 ? "FAILED" : "PENDING");
                assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragment_similarities WHERE user_id=?", Integer.class, owner.id())).isZero();
            }
        } finally { jdbc.execute("DROP TRIGGER " + trigger); }
        discovery.start(owner.id(), id, 1);
        assertThat(discovery.runOnce()).isTrue();
        assertThat(discovery.get(owner.id(), id, null, 0, 20).items()).hasSize(1);
    }

    @Test void discoveryFindsContentAcrossDifferentLinksAndSkipsUnrelatedVideos() throws Exception {
        var owner = login();
        int number = 0;
        long current = 0;
        for (String text : List.of("导数是函数在某一点的变化率", "烘焙面包需要提前预热烤箱", "导数是函数在某一点的变化率")) {
            var video = pending(owner, "教学", "课程", "作者" + ++number, "LEARNING");
            current = video.fragmentId();
            knowledge.insertSentence(current, owner.id(), 0,
                    new TingwuResult.Sentence("0","0",0,1000,2000,text));
            assertThat(new IndexWorker(indexes, model).runOnce()).isTrue();
        }
        discovery.start(owner.id(), current, 0);
        assertThat(discovery.runOnce()).isTrue();
        assertThat(discovery.runOnce()).isTrue();
        var done = discovery.get(owner.id(), current, null, 0, 20);
        assertThat(done.status()).isEqualTo("COMPLETE");
        assertThat(done.items()).hasSize(1);
        assertThat(done.items().getFirst().relation()).isEqualTo("SIMILAR_CONTENT");
        assertThat(done.items().getFirst().author()).isEqualTo("作者1");
        assertThat(done.items().getFirst().knowledgeScore()).isGreaterThan(.99);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragment_similarities WHERE user_id=?", Integer.class, owner.id())).isOne();
        long ref = done.items().getFirst().fragmentId();
        var tool = tools.bind(new com.fragpicker.auth.CurrentUser(owner.id()));
        var list = dev.langchain4j.agent.tool.ToolExecutionRequest.builder().name("findSimilarKnowledge")
                .arguments("{\"fragmentId\":" + current + "}").build();
        var page = json.readTree(tool.execute(list));
        assertThat(page.path("scanStatus").asText()).isEqualTo("COMPLETE");
        assertThat(page.at("/items/0/fragmentId").asLong()).isEqualTo(ref);
        assertThat(tool.cards()).isEmpty();
        var compare = dev.langchain4j.agent.tool.ToolExecutionRequest.builder().name("findSimilarKnowledge")
                .arguments("{\"fragmentId\":" + current + ",\"referenceId\":" + ref + "}").build();
        jdbc.update("DELETE FROM fragment_similarities WHERE user_id=?", owner.id());
        var answer = tool.execute(compare);
        assertThat(answer).doesNotContain("media?", "embedding", "烘焙", "sha256");
        var result = json.readTree(answer);
        assertThat(result.at("/items/0/status").asText()).as(answer).isEqualTo("IDENTICAL");
        for (String side : List.of("current", "reference")) {
            var quote = result.at("/items/0/" + side);
            var card = tool.resolve(quote.path("citation").asText());
            assertThat(card.fragmentId()).isEqualTo(side.equals("current") ? current : ref);
            assertThat(card.match().text()).isEqualTo("导数是函数在某一点的变化率");
            assertThat(card.match().startMs()).isEqualTo(1000L);
        }
        var other = login();
        var foreign = pending(other, "私有摘要", "其他课程", "他人", "LEARNING");
        assertThat(tool.findSimilarKnowledge(current, foreign.fragmentId()))
                .contains("FRAGMENT_NOT_FOUND").doesNotContain("私有摘要");
        assertThat(tool.cards()).hasSize(2);
        var outsider = tools.bind(new com.fragpicker.auth.CurrentUser(other.id()));
        assertThat(outsider.execute(list)).contains("FRAGMENT_NOT_FOUND");
        assertThat(outsider.execute(compare)).contains("FRAGMENT_NOT_FOUND");
        assertThat(outsider.cards()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragment_similarities WHERE user_id=?", Integer.class, owner.id())).isZero();
        assertThat(discovery.get(owner.id(), current, null, 0, 5).generation()).isEqualTo(done.generation());
    }

    @Autowired com.fragpicker.ingestion.deletion.DeletionService graphDeletes;

    @Test void projectsOwnedConceptsWithSharedEvidenceAcrossVideosAndPrunesOnlyLastMention() {
        var owner = login();
        var other = login();
        var first = pending(owner, "摘要独有", "课程", "甲", "TECHNOLOGY");
        var second = pending(owner, "摘要独有", "课程", "乙", "TECHNOLOGY");
        var third = pending(other, "摘要独有", "课程", "丙", "TECHNOLOGY");
        for (var item : List.of(first, second, third)) {
            jdbc.update("""
                UPDATE fragment_knowledge SET keywords=JSON_ARRAY('Ｒｅｄｉｓ','redis','缓存','摘要独有','red')
                WHERE fragment_id=?
                """, item.fragmentId());
            ready(item, 1, "Redis 用作缓存");
        }
        String nodes = "SELECT COUNT(*) FROM knowledge_concepts WHERE user_id=?";
        String edges = "SELECT COUNT(*) FROM concept_relations WHERE user_id=? AND relation_kind='RELATED_TO'";
        assertThat(jdbc.queryForObject(nodes, Integer.class, owner.id())).isEqualTo(2);
        assertThat(jdbc.queryForObject(edges, Integer.class, owner.id())).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT name_key FROM concept_aliases WHERE user_id=?", String.class, owner.id()))
                .containsExactlyInAnyOrder("redis", "缓存");
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT concept_id) FROM concept_aliases WHERE name_key='redis' AND user_id IN (?,?)",
                Integer.class, owner.id(), other.id())).isEqualTo(2);
        graphDeletes.delete(owner.id(), first.fragmentId());
        assertThat(jdbc.queryForObject(edges, Integer.class, owner.id())).isOne();
        assertThat(jdbc.queryForObject(nodes, Integer.class, owner.id())).isEqualTo(2);
        graphDeletes.delete(owner.id(), second.fragmentId());
        assertThat(jdbc.queryForObject(nodes, Integer.class, owner.id())).isZero();
        assertThat(jdbc.queryForObject(edges, Integer.class, other.id())).isOne();
    }

    @Autowired com.fragpicker.ingestion.VisualJobStore visualRefreshStore;
    @Autowired com.fragpicker.knowledge.backfill.VisualIndexRefreshMapper refreshData;
    @Autowired com.fragpicker.knowledge.backfill.VisualIndexRefreshService refreshService;
    @Autowired org.springframework.context.ApplicationEventPublisher refreshEvents;

    @Test void lateOcrDurablyQueuesOneVisualOriginRebuildAndConvergesWithoutALoop() {
        var owner=login();var item=pending(owner,"普通摘要","课程","甲","TECHNOLOGY");ready(item,1,"普通原文");
        var lease=beginRefreshVisual(owner,item);finishRefreshVisual(lease);
        assertThat(refreshTaskCount(owner)).isZero();
        var worker=new com.fragpicker.knowledge.backfill.VisualIndexRefreshWorker(refreshData,refreshService);
        assertThat(worker.runOnce()).isTrue();long task=refreshTask(owner,item);
        assertThat(graphGet(owner,"/api/v1/backfills/index/"+task).getBody().path("origin").asText()).isEqualTo("VISUAL");
        assertThat(backfillState(owner,task)).isEqualTo("PENDING");
        assertThat(jdbc.queryForObject("SELECT status FROM fragments WHERE id=?",String.class,item.fragmentId())).isEqualTo("READY");
        replayVisualRefresh(owner,item);refreshService.reconcile(owner.id(),item.fragmentId());
        assertThat(refreshTaskCount(owner)).isOne();
        var build=indexes.claim().orElseThrow();assertThat(indexes.complete(build,backfillChunks(build))).isTrue();
        assertThat(backfillState(owner,task)).isEqualTo("SUCCEEDED");
        refreshService.reconcile(owner.id(),item.fragmentId());
        assertThat(refreshTaskCount(owner)).isOne();
        assertThat(jdbc.queryForObject("SELECT last_reason FROM visual_index_refresh WHERE user_id=? AND fragment_id=?",String.class,owner.id(),item.fragmentId())).isEqualTo("COVERED");
        assertThat(worker.runOnce()).isFalse();
        assertThat(graphGet(owner,"/api/v1/concepts?query=HTTP").getBody().path("items")).hasSize(1);
    }
    @Test void visualFinishingBeforeTheFirstIndexDoesNotScheduleARedundantRebuild() {
        var owner=login();var item=pending(owner,"普通摘要","课程","甲","TECHNOLOGY");
        var visual=beginRefreshVisual(owner,item);finishRefreshVisual(visual);
        refreshService.reconcile(owner.id(),item.fragmentId());assertThat(refreshTaskCount(owner)).isZero();
        assertThat(jdbc.queryForObject("SELECT last_reason FROM visual_index_refresh WHERE user_id=?",String.class,owner.id())).isEqualTo("NOT_READY");
        var initial=indexes.claim().orElseThrow();assertThat(indexes.complete(initial,backfillChunks(initial))).isTrue();
        refreshService.reconcile(owner.id(),item.fragmentId());
        assertThat(refreshTaskCount(owner)).isZero();
        assertThat(jdbc.queryForObject("SELECT handled_revision=revision FROM visual_index_refresh WHERE user_id=?",Boolean.class,owner.id())).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragment_index_chunks WHERE fragment_id=? AND source_kind='OCR'",Integer.class,item.fragmentId())).isOne();
    }
    @Test void ocrFinishingDuringInitialIndexComputationIsRecoveredAfterPublication() {
        var owner=login();var item=pending(owner,"普通摘要","课程","甲","TECHNOLOGY");
        var visual=beginRefreshVisual(owner,item);var initial=indexes.claim().orElseThrow();
        var beforeOcr=backfillChunks(initial);assertThat(beforeOcr.stream().anyMatch(c->c.text().kind().equals("OCR"))).isFalse();
        finishRefreshVisual(visual);refreshService.reconcile(owner.id(),item.fragmentId());
        assertThat(refreshTaskCount(owner)).isZero();
        assertThat(indexes.complete(initial,beforeOcr)).isTrue();
        refreshService.reconcile(owner.id(),item.fragmentId());assertThat(refreshTaskCount(owner)).isOne();
        var rebuild=indexes.claim().orElseThrow();assertThat(indexes.complete(rebuild,backfillChunks(rebuild))).isTrue();
        refreshService.reconcile(owner.id(),item.fragmentId());
        assertThat(refreshData.missing(owner.id(),item.fragmentId())).isZero();assertThat(refreshTaskCount(owner)).isOne();
    }
    @Test void manualPauseAndCancellationAreNotOverriddenByVisualOrIndexEventReplays() {
        var owner=login();var item=pending(owner,"普通摘要","课程","甲","TECHNOLOGY");ready(item,1,"普通原文");
        long task=startBackfill(owner,item,UUID.randomUUID().toString());var build=indexes.claim().orElseThrow();
        var visual=beginRefreshVisual(owner,item);finishRefreshVisual(visual);
        refreshService.reconcile(owner.id(),item.fragmentId());
        assertThat(jdbc.queryForObject("SELECT observed_task_id FROM visual_index_refresh WHERE user_id=?",Long.class,owner.id())).isEqualTo(task);
        assertThat(backfillChange(owner,task,"pause","RUNNING").getStatusCode()).isEqualTo(HttpStatus.OK);
        refreshService.reconcile(owner.id(),item.fragmentId());assertThat(backfillState(owner,task)).isEqualTo("PAUSED");
        assertThat(backfillChange(owner,task,"cancel","PAUSED").getStatusCode()).isEqualTo(HttpStatus.OK);
        replayVisualRefresh(owner,item);
        new org.springframework.transaction.support.TransactionTemplate(backfillTransactions).executeWithoutResult(tx->refreshEvents.publishEvent(new IndexStore.Published(owner.id(),item.fragmentId())));
        refreshService.reconcile(owner.id(),item.fragmentId());
        assertThat(refreshTaskCount(owner)).isOne();assertThat(backfillState(owner,task)).isEqualTo("CANCELLED");
        assertThat(indexes.renew(build)).isFalse();
        assertThat(jdbc.queryForObject("SELECT last_reason FROM visual_index_refresh WHERE user_id=?",String.class,owner.id())).isEqualTo("HELD_CANCELLED");
    }
    @Test void failedOrCancelledAutomaticTasksDoNotRestartAndManualRetryRemainsAvailable() {
        for(boolean cancel:List.of(false,true)){
            var owner=login();var item=pending(owner,"普通摘要","课程","甲","TECHNOLOGY");ready(item,1,"普通原文");
            finishRefreshVisual(beginRefreshVisual(owner,item));refreshService.reconcile(owner.id(),item.fragmentId());long task=refreshTask(owner,item);
            if(cancel)assertThat(backfillChange(owner,task,"cancel","PENDING").getStatusCode()).isEqualTo(HttpStatus.OK);
            else {var build=indexes.claim().orElseThrow();assertThat(indexes.fail(build,"INDEX_MODEL_UNAVAILABLE",false)).isTrue();}
            replayVisualRefresh(owner,item);refreshService.reconcile(owner.id(),item.fragmentId());
            assertThat(refreshTaskCount(owner)).isOne();
            long manual=startBackfill(owner,item,UUID.randomUUID().toString());
            assertThat(graphGet(owner,"/api/v1/backfills/index/"+manual).getBody().path("origin").asText()).isEqualTo("MANUAL");
            var retry=indexes.claim().orElseThrow();assertThat(indexes.complete(retry,backfillChunks(retry))).isTrue();
            refreshService.reconcile(owner.id(),item.fragmentId());assertThat(refreshTaskCount(owner)).isEqualTo(2);
        }
    }
    @Test void sourceRollbackRollsBackItsRefreshEventAndDeletionClearsTheDurableQueue() {
        var owner=login();var item=pending(owner,"普通摘要","课程","甲","TECHNOLOGY");ready(item,1,"普通原文");
        var visual=beginRefreshVisual(owner,item);
        long before=jdbc.queryForObject("SELECT revision FROM visual_index_refresh WHERE user_id=?",Long.class,owner.id());
        assertThatThrownBy(()->new org.springframework.transaction.support.TransactionTemplate(backfillTransactions).executeWithoutResult(tx->{
            finishRefreshVisual(visual);throw new IllegalStateException("fixture rollback");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(jdbc.queryForObject("SELECT revision FROM visual_index_refresh WHERE user_id=?",Long.class,owner.id())).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragment_visual_frames WHERE fragment_id=?",Integer.class,item.fragmentId())).isZero();
        assertThat(visualRefreshStore.status(owner.id(),item.fragmentId())).isEqualTo("RUNNING");
        finishRefreshVisual(visual);refreshService.reconcile(owner.id(),item.fragmentId());long task=refreshTask(owner,item);
        graphDeletes.delete(owner.id(),item.fragmentId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visual_index_refresh WHERE user_id=?",Integer.class,owner.id())).isZero();
        assertThat(graphGet(owner,"/api/v1/backfills/index/"+task).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
    @Test void refreshWorkerRetriesPersistedMetadataAfterATransientEnqueueFailure() {
        var owner=login();var item=pending(owner,"普通摘要","课程","甲","TECHNOLOGY");ready(item,1,"普通原文");
        finishRefreshVisual(beginRefreshVisual(owner,item));
        jdbc.execute("CREATE TRIGGER reject_visual_refresh BEFORE INSERT ON backfill_jobs FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Test refresh retry'");
        try{assertThat(new com.fragpicker.knowledge.backfill.VisualIndexRefreshWorker(refreshData,refreshService).runOnce()).isTrue();}
        finally{jdbc.execute("DROP TRIGGER reject_visual_refresh");}
        assertThat(refreshTaskCount(owner)).isZero();
        assertThat(jdbc.queryForObject("SELECT last_reason FROM visual_index_refresh WHERE user_id=?",String.class,owner.id())).isEqualTo("REFRESH_INTERNAL_ERROR");
        jdbc.update("UPDATE visual_index_refresh SET due_at='2000-01-01' WHERE user_id=?",owner.id());
        assertThat(new com.fragpicker.knowledge.backfill.VisualIndexRefreshWorker(refreshData,refreshService).runOnce()).isTrue();
        assertThat(refreshTaskCount(owner)).isOne();
    }
    private com.fragpicker.ingestion.VisualJobStore.Lease beginRefreshVisual(Account owner,SubmissionResponse item){
        jdbc.update("INSERT INTO fragment_stored_media(fragment_id,user_id,kind,bucket,object_key,size_bytes,sha256,content_type,stored_at) VALUES(?,?,'VIDEO','test-private','fixture/video',10,REPEAT('a',64),'video/mp4',UTC_TIMESTAMP(3))",item.fragmentId(),owner.id());
        assertThat(visualRefreshStore.enqueue(owner.id(),item.fragmentId())).isTrue();
        var lease=visualRefreshStore.claim().orElseThrow();assertThat(lease.fragmentId()).isEqualTo(item.fragmentId());return lease;
    }
    private void finishRefreshVisual(com.fragpicker.ingestion.VisualJobStore.Lease lease){
        String hash="b".repeat(64);
        var media=new com.fragpicker.integration.oss.StoredMedia("test-private","users/"+lease.userId()+"/fragments/"+lease.fragmentId()+"/frame/"+hash,64,hash,"image/jpeg");
        var ocr=new com.fragpicker.integration.visual.VisualClient.Ocr(com.fragpicker.integration.visual.VisualClient.Status.OK,"fixture","HTTP画面原文",List.of());
        assertThat(visualRefreshStore.complete(lease,List.of(new com.fragpicker.ingestion.VisualJobStore.SavedFrame(1500,"a".repeat(64),media,ocr)))).isTrue();
    }
    private void replayVisualRefresh(Account owner,SubmissionResponse item){
        new org.springframework.transaction.support.TransactionTemplate(backfillTransactions).executeWithoutResult(tx->refreshEvents.publishEvent(new com.fragpicker.ingestion.VisualJobStore.Completed(owner.id(),item.fragmentId())));
    }
    private int refreshTaskCount(Account owner){return jdbc.queryForObject("SELECT COUNT(*) FROM backfill_jobs WHERE user_id=?",Integer.class,owner.id());}
    private long refreshTask(Account owner,SubmissionResponse item){return jdbc.queryForObject("SELECT id FROM backfill_jobs WHERE user_id=? AND fragment_id=?",Long.class,owner.id(),item.fragmentId());}

    @Test void indexBackfillKeepsOldSearchAndGraphVisibleUntilAtomicPublication() {
        var owner=login();var item=pending(owner,"API摘要","课程","甲","TECHNOLOGY");ready(item,1,"API原始来源");
        knowledge.insertSentence(item.fragmentId(),owner.id(),0,new TingwuResult.Sentence("0","0",0,1000,2000,"API原始来源"));
        jdbc.update("INSERT INTO visual_jobs(fragment_id,user_id,source_sha256,status,due_at,created_at,updated_at) VALUES(?,?,REPEAT('a',64),'READY',NOW(),NOW(),NOW())",item.fragmentId(),owner.id());
        jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(?,?,9000,REPEAT('a',64),'test-private','fixture',REPEAT('b',64),64,'OK','HTTP画面原文',JSON_OBJECT())",item.fragmentId(),owner.id());
        long digestVersion=jdbc.queryForObject("SELECT version FROM daily_digest_changes WHERE user_id=?",Long.class,owner.id());
        String key=UUID.randomUUID().toString();long task=startBackfill(owner,item,key);
        assertThat(startBackfill(owner,item,key)).isEqualTo(task);
        assertThat(backfillState(owner,task)).isEqualTo("PENDING");assertOldIndex(owner,item,"API原始来源");
        var lease=indexes.claim().orElseThrow();assertThat(backfillState(owner,task)).isEqualTo("RUNNING");
        indexes.progress(lease,1,3);
        assertThat(graphGet(owner,"/api/v1/backfills/index/"+task).getBody().path("processedChunks").asInt()).isEqualTo(1);
        assertOldIndex(owner,item,"API原始来源");
        assertThat(graphGet(owner,"/api/v1/concepts?query=HTTP").getBody().path("items")).isEmpty();
        var chunks=backfillChunks(lease);assertThat(indexes.complete(lease,chunks)).isTrue();
        assertThat(backfillState(owner,task)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT version FROM daily_digest_changes WHERE user_id=?",Long.class,owner.id())).isEqualTo(digestVersion);
        var status=graphGet(owner,"/api/v1/backfills/index/"+task).getBody();
        assertThat(status.path("processedChunks").asInt()).isEqualTo(chunks.size());
        assertThat(status.path("totalChunks").asInt()).isEqualTo(chunks.size());assertThat(status.path("completedAt").isNull()).isFalse();
        assertThat(jdbc.queryForObject("SELECT status FROM fragments WHERE id=?",String.class,item.fragmentId())).isEqualTo("READY");
        long concept=graphGet(owner,"/api/v1/concepts?query=HTTP").getBody().at("/items/0/id").asLong();
        var proof=graphGet(owner,"/api/v1/concepts/"+concept+"/segments").getBody().at("/items/0");
        assertThat(proof.path("sourceKind").asText()).isEqualTo("OCR");assertThat(proof.path("startMs").asLong()).isEqualTo(9000);
        assertThat(indexes.complete(lease,chunks)).isFalse();
        var another=pending(owner,"摘要","另一个课程","乙","LEARNING");ready(another,1,"API另一份原文");
        assertThat(backfillPost(owner,"/api/v1/backfills/index",key,Map.of("fragmentId",another.fragmentId())).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }
    @Test void explicitlySelectedIndexUpgradeCanPopulateAPreviouslyEmptyLocalGraph() {
        var owner=login();var item=pending(owner,"普通摘要","课程","甲","TECHNOLOGY");ready(item,1,"普通原文");
        assertThat(graphGet(owner,"/api/v1/concepts").getBody().path("items")).isEmpty();
        jdbc.update("INSERT INTO visual_jobs(fragment_id,user_id,source_sha256,status,due_at,created_at,updated_at) VALUES(?,?,REPEAT('a',64),'READY',NOW(),NOW(),NOW())",item.fragmentId(),owner.id());
        jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(?,?,9000,REPEAT('a',64),'test-private','fixture',REPEAT('b',64),64,'OK','HTTP画面原文',JSON_OBJECT())",item.fragmentId(),owner.id());
        long task=startBackfill(owner,item,UUID.randomUUID().toString());var lease=indexes.claim().orElseThrow();
        assertThat(indexes.complete(lease,backfillChunks(lease))).isTrue();
        assertThat(backfillState(owner,task)).isEqualTo("SUCCEEDED");
        assertThat(graphGet(owner,"/api/v1/concepts?query=HTTP").getBody().path("items")).hasSize(1);
    }
    @Test void pausingResumingAndCancellingIndexBackfillsFenceEveryOldLease() {
        var owner=login();var item=pending(owner,"API摘要","课程","甲","TECHNOLOGY");ready(item,1,"API原始来源");
        long task=startBackfill(owner,item,UUID.randomUUID().toString());var first=indexes.claim().orElseThrow();
        long oldRevision=graphGet(owner,"/api/v1/backfills/index/"+task).getBody().path("revision").asLong();
        var chunks=backfillChunks(first);
        assertThat(backfillChange(owner,task,"pause","RUNNING").getBody().path("state").asText()).isEqualTo("PAUSED");
        assertThat(indexes.renew(first)).isFalse();assertThat(indexes.complete(first,chunks)).isFalse();assertOldIndex(owner,item,"API原始来源");
        assertThat(backfillChange(owner,task,"pause","RUNNING").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(backfillChange(owner,task,"resume","PAUSED").getBody().path("state").asText()).isEqualTo("PENDING");
        var second=indexes.claim().orElseThrow();assertThat(second.version()).isGreaterThan(first.version());
        assertThat(backfillPost(owner,"/api/v1/backfills/index/"+task+"/pause",null,Map.of("expectedState","RUNNING","expectedRevision",oldRevision)).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(backfillChange(owner,task,"cancel","RUNNING").getBody().path("state").asText()).isEqualTo("CANCELLED");
        assertThat(indexes.complete(second,chunks)).isFalse();assertThat(indexes.fail(second,"INDEX_INTERNAL_ERROR",true)).isFalse();
        assertOldIndex(owner,item,"API原始来源");
        assertThat(backfillChange(owner,task,"cancel","RUNNING").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(startBackfill(owner,item,UUID.randomUUID().toString())).isNotEqualTo(task);
    }
    @Test void failedAndExpiredBackgroundRebuildsPreserveTheExistingManifestAndCanBeRetried() {
        var owner=login();var item=pending(owner,"API摘要","课程","甲","TECHNOLOGY");ready(item,1,"API原始来源");
        long task=startBackfill(owner,item,UUID.randomUUID().toString());var first=indexes.claim().orElseThrow();
        assertThat(indexes.fail(first,"INDEX_MODEL_UNAVAILABLE",true)).isTrue();
        assertThat(backfillState(owner,task)).isEqualTo("PENDING");assertOldIndex(owner,item,"API原始来源");
        jdbc.update("UPDATE ingestion_jobs SET next_attempt_at='2000-01-01' WHERE id=?",item.jobId());
        var second=indexes.claim().orElseThrow();assertThat(indexes.fail(second,"INDEX_SOURCE_EMPTY",false)).isTrue();
        assertThat(backfillState(owner,task)).isEqualTo("FAILED");assertOldIndex(owner,item,"API原始来源");
        long retry=startBackfill(owner,item,UUID.randomUUID().toString());
        jdbc.update("UPDATE ingestion_jobs SET index_attempt_count=3 WHERE id=?",item.jobId());
        assertThat(indexes.claim()).isEmpty();assertThat(backfillState(owner,retry)).isEqualTo("FAILED");
        assertThat(graphGet(owner,"/api/v1/backfills/index/"+retry).getBody().path("errorCode").asText()).isEqualTo("INDEX_LEASE_EXPIRED");
        assertOldIndex(owner,item,"API原始来源");
    }
    @Test void failedIndexPublicationRollsBackOldGraphAndBackgroundTaskTogether() {
        var owner=login();var item=pending(owner,"摘要","课程","甲","TECHNOLOGY");ready(item,1,"API HTTP");
        long task=startBackfill(owner,item,UUID.randomUUID().toString());var lease=indexes.claim().orElseThrow();
        var chunks=backfillChunks(lease);
        jdbc.execute("CREATE TRIGGER reject_backfill_chunk BEFORE INSERT ON fragment_index_chunks FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Test publication rollback'");
        try{assertThatThrownBy(()->indexes.complete(lease,chunks)).isInstanceOf(org.springframework.dao.DataAccessException.class);}
        finally{jdbc.execute("DROP TRIGGER reject_backfill_chunk");}
        assertThat(backfillState(owner,task)).isEqualTo("RUNNING");assertOldIndex(owner,item,"API HTTP");
        assertThat(graphGet(owner,"/api/v1/concepts").getBody().path("items")).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM concept_relations WHERE user_id=?",Integer.class,owner.id())).isOne();
        assertThat(indexes.fail(lease,"INDEX_INTERNAL_ERROR",false)).isTrue();assertOldIndex(owner,item,"API HTTP");
    }
    @Test void backfillHttpChecksOwnershipExpectedStatesPaginationAndDeletionCleanup() {
        assertThat(http.postForEntity("/api/v1/backfills/index",Map.of("fragmentId",1),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        var owner=login();var stranger=login();var first=pending(owner,"API摘要","甲","甲","TECHNOLOGY");ready(first,1,"API原始来源");
        var second=pending(owner,"API摘要","乙","乙","TECHNOLOGY");ready(second,1,"API另一来源");
        long a=startBackfill(owner,first,UUID.randomUUID().toString()),b=startBackfill(owner,second,UUID.randomUUID().toString());
        assertThat(graphGet(stranger,"/api/v1/backfills/index/"+a).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(backfillChange(stranger,a,"cancel","PENDING").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(graphGet(stranger,"/api/v1/backfills/index").getBody().path("items")).isEmpty();
        assertThat(backfillPost(stranger,"/api/v1/backfills/index",UUID.randomUUID().toString(),Map.of("fragmentId",first.fragmentId())).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(backfillPost(owner,"/api/v1/backfills/index","bad",Map.of("fragmentId",first.fragmentId())).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(backfillPost(owner,"/api/v1/backfills/index",UUID.randomUUID().toString(),Map.of("fragmentId",0)).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(backfillChange(owner,a,"pause","RUNNING").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(backfillChange(owner,a,"pause","OTHER").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(backfillPost(owner,"/api/v1/backfills/index/"+a+"/pause",null,Map.of("expectedState","PENDING")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(backfillPost(owner,"/api/v1/backfills/index/"+a+"/pause",null,Map.of("expectedState","PENDING","expectedRevision",-1)).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(backfillChange(owner,a,"pause","PENDING").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(backfillPost(owner,"/api/v1/backfills/index",UUID.randomUUID().toString(),Map.of("fragmentId",first.fragmentId())).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        var page=graphGet(owner,"/api/v1/backfills/index?limit=1");assertThat(page.getHeaders().getCacheControl()).contains("no-store");
        assertThat(page.getBody().path("items")).hasSize(1);assertThat(page.getBody().path("nextAfter").asLong()).isEqualTo(a);
        assertThat(graphGet(owner,"/api/v1/backfills/index?after="+a).getBody().at("/items/0/id").asLong()).isEqualTo(b);
        assertThat(graphGet(owner,"/api/v1/backfills/index?limit=51").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(graphGet(owner,"/api/v1/backfills/index?after=-1").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        graphDeletes.delete(owner.id(),first.fragmentId());
        assertThat(graphGet(owner,"/api/v1/backfills/index/"+a).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM backfill_jobs WHERE fragment_id=?",Integer.class,first.fragmentId())).isZero();
        assertThat(backfillState(owner,b)).isEqualTo("PENDING");
    }
    @Test void indexBackfillWorkerPublishesRealProgressWithoutEmbeddingInsideATransaction() {
        var owner=login();var item=pending(owner,"API摘要","课程","甲","TECHNOLOGY");ready(item,1,"API原始来源");
        for(int i=0;i<20;i++)knowledge.insertSentence(item.fragmentId(),owner.id(),i,new TingwuResult.Sentence("0","0",i,i*1000L,(i+1)*1000L,"API原文第"+i+"段"));
        long task=startBackfill(owner,item,UUID.randomUUID().toString());
        var embedding=org.mockito.Mockito.mock(LocalEmbeddingService.class);var observed=new ArrayList<Integer>();
        org.mockito.Mockito.when(embedding.embedDocuments(org.mockito.ArgumentMatchers.anyList())).thenAnswer(call->{
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var status=graphGet(owner,"/api/v1/backfills/index/"+task).getBody();assertThat(status.path("state").asText()).isEqualTo("RUNNING");
            observed.add(status.path("processedChunks").asInt());
            float[] unit=new float[512];unit[0]=1;List<String> texts=call.getArgument(0);
            return texts.stream().map(t->dev.langchain4j.data.embedding.Embedding.from(unit.clone())).toList();
        });
        assertThat(new IndexWorker(indexes,embedding).runOnce()).isTrue();
        assertThat(observed).contains(0,16);assertThat(backfillState(owner,task)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT status FROM fragments WHERE id=?",String.class,item.fragmentId())).isEqualTo("READY");
    }
    @Autowired org.springframework.transaction.PlatformTransactionManager backfillTransactions;
    @Test void aSearchSnapshotRemainsConsistentWhenAnotherThreadPublishesANewManifest() throws Exception {
        var owner=login();var item=pending(owner,"API摘要","课程","甲","TECHNOLOGY");ready(item,1,"API原始来源");
        long task=startBackfill(owner,item,UUID.randomUUID().toString());var lease=indexes.claim().orElseThrow();
        float[] unit=new float[512];unit[0]=1;
        var next=List.of(new IndexedChunk(new TextChunk("TRANSCRIPT",0,1000L,2000L,"HTTP替换后的新原文"),VectorCodec.encode(unit)));
        var embedding=org.mockito.Mockito.mock(LocalEmbeddingService.class);
        org.mockito.Mockito.when(embedding.embedQuery(org.mockito.ArgumentMatchers.anyString())).thenAnswer(call->{
            assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isTrue();
            try(var pool=java.util.concurrent.Executors.newSingleThreadExecutor()){
                assertThat(pool.submit(()->indexes.complete(lease,next)).get(10,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            }
            return dev.langchain4j.data.embedding.Embedding.from(unit);
        });
        var local=new SearchService(data,embedding,new SearchProperties(100,Duration.ofSeconds(15),.4,.1),json);
        var factory=new org.springframework.aop.framework.ProxyFactory(local);factory.setProxyTargetClass(true);
        var advice=new org.springframework.transaction.interceptor.TransactionInterceptor();
        advice.setTransactionManager(backfillTransactions);
        advice.setTransactionAttributeSource(new org.springframework.transaction.annotation.AnnotationTransactionAttributeSource());
        factory.addAdvice(advice);
        var snapshot=(SearchService)factory.getProxy();
        try{var result=snapshot.search(owner.id(),new SearchRequest("API",null,null,null,null,null,20));
            assertThat(result.items()).hasSize(1);assertThat(result.items().getFirst().match().text()).isEqualTo("API原始来源");}
        finally{local.releaseIndex();}
        assertThat(backfillState(owner,task)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT content FROM fragment_index_chunks WHERE fragment_id=?",String.class,item.fragmentId())).isEqualTo("HTTP替换后的新原文");
    }
    @Test void concurrentBackfillRetriesCreateOnlyOneOwnedTask() throws Exception {
        var owner=login();var item=pending(owner,"API摘要","课程","甲","TECHNOLOGY");ready(item,1,"API原始来源");
        String key=UUID.randomUUID().toString();
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
            var a=pool.submit(()->startBackfill(owner,item,key));var b=pool.submit(()->startBackfill(owner,item,key));
            assertThat(a.get(10,java.util.concurrent.TimeUnit.SECONDS)).isEqualTo(b.get(10,java.util.concurrent.TimeUnit.SECONDS));
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM backfill_jobs WHERE user_id=?",Integer.class,owner.id())).isOne();
        assertThat(backfillPost(owner,"/api/v1/backfills/index",UUID.randomUUID().toString(),Map.of("fragmentId",item.fragmentId())).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }
    private long startBackfill(Account owner,SubmissionResponse item,String key){
        var response=backfillPost(owner,"/api/v1/backfills/index",key,Map.of("fragmentId",item.fragmentId()));
        assertThat(response.getStatusCode()).as(response.getBody().toString()).isEqualTo(HttpStatus.ACCEPTED);return response.getBody().path("id").asLong();
    }
    private ResponseEntity<JsonNode> backfillPost(Account owner,String path,String key,Object body){
        var headers=new HttpHeaders();headers.setBearerAuth(owner.token());headers.setContentType(MediaType.APPLICATION_JSON);if(key!=null)headers.set("Idempotency-Key",key);
        return http.postForEntity(path,new HttpEntity<>(body,headers),JsonNode.class);
    }
    private ResponseEntity<JsonNode> backfillChange(Account owner,long id,String action,String expected){
        long revision=graphGet(owner,"/api/v1/backfills/index/"+id).getBody().path("revision").asLong();
        return backfillPost(owner,"/api/v1/backfills/index/"+id+"/"+action,null,Map.of("expectedState",expected,"expectedRevision",revision));
    }
    private String backfillState(Account owner,long id){return graphGet(owner,"/api/v1/backfills/index/"+id).getBody().path("state").asText();}
    private List<IndexedChunk> backfillChunks(IndexLease lease){float[] unit=new float[512];unit[0]=1;return indexes.chunks(lease).stream().map(c->new IndexedChunk(c,VectorCodec.encode(unit))).toList();}
    private void assertOldIndex(Account owner,SubmissionResponse item,String original){
        assertThat(jdbc.queryForObject("SELECT status FROM fragments WHERE id=?",String.class,item.fragmentId())).isEqualTo("READY");
        assertThat(jdbc.queryForObject("SELECT content FROM fragment_index_chunks WHERE fragment_id=? ORDER BY ordinal LIMIT 1",String.class,item.fragmentId())).isEqualTo(original);
        assertThat(post(owner,Map.of("query","API")).getBody().path("items")).isNotEmpty();
    }

    @Test void structuredConceptCandidatesNeedAnExactDirectQuoteAndPreserveManualKindsOnReindex() throws Exception {
        var owner=login(); var other=login();
        var item=pending(owner,"牛顿摘要","方法课程","甲","LEARNING");
        String candidates = """
            [{"name":"牛顿","kind":"PERSON","quote":"牛顿演示差商法。"},
             {"name":"差商法","kind":"METHOD","quote":"牛顿演示差商法。"},
             {"name":"虚构人物","kind":"PERSON","quote":"虚构人物只在摘要。"},null,
             {"name":"错误类型","kind":"UNKNOWN","quote":"错误类型"}]
            """;
        jdbc.update("UPDATE fragment_knowledge SET concept_candidates=? WHERE fragment_id=?",candidates,item.fragmentId());
        var lease=indexes.claim().orElseThrow(); float[] unit=new float[512];unit[0]=1;var vector=VectorCodec.encode(unit);
        assertThat(indexes.complete(lease,List.of(
            new IndexedChunk(new TextChunk("SUMMARY",null,null,null,"虚构人物只在摘要。"),vector),
            new IndexedChunk(new TextChunk("TRANSCRIPT",0,1000L,2000L,"牛顿演示差商法。"),vector),
            new IndexedChunk(new TextChunk("OCR",0,3000L,3000L,"牛顿在另一画面。"),vector)))).isTrue();
        var list=graphGet(owner,"/api/v1/concepts").getBody().path("items");
        assertThat(list).hasSize(2);
        assertThat(graphGet(other,"/api/v1/concepts").getBody().path("items")).isEmpty();
        long person=graphGet(owner,"/api/v1/concepts?query=牛顿").getBody().at("/items/0/id").asLong();
        assertThat(graphGet(owner,"/api/v1/concepts?query=牛顿").getBody().at("/items/0/kind").asText()).isEqualTo("PERSON");
        var mentions=graphGet(owner,"/api/v1/concepts/"+person+"/segments").getBody().path("items");
        assertThat(mentions).hasSize(1);
        assertThat(mentions.get(0).path("origin").asText()).isEqualTo("MODEL");
        assertThat(mentions.get(0).path("startMs").asLong()).isEqualTo(1000);
        assertThat(graphGet(other,"/api/v1/concepts/"+person+"/segments").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        jdbc.update("UPDATE knowledge_concepts SET kind='TERM' WHERE user_id=? AND id=?",owner.id(),person);
        jdbc.update("UPDATE ingestion_jobs SET stage='INDEX_PENDING',next_attempt_at=NOW() WHERE id=?",item.jobId());
        jdbc.update("UPDATE fragments SET status='INDEX_PENDING' WHERE id=?",item.fragmentId());
        ready(item,1,"牛顿演示差商法。");
        assertThat(graphGet(owner,"/api/v1/concepts?query=牛顿").getBody().at("/items/0/kind").asText()).isEqualTo("TERM");
        assertThat(graphGet(owner,"/api/v1/concepts").getBody().path("items")).hasSize(2);
        graphDeletes.delete(owner.id(),item.fragmentId());
        assertThat(graphGet(owner,"/api/v1/concepts").getBody().path("items")).isEmpty();
    }
    @Test void reindexReplacesOcrEvidenceButNeverTreatsSummaryAsProof() {
        var owner = login();
        var item = pending(owner, "SQL", "课程", "甲", "TECHNOLOGY");
        var lease = indexes.claim().orElseThrow();
        float[] unit = new float[512];
        unit[0] = 1;
        byte[] vector = VectorCodec.encode(unit);
        assertThat(indexes.complete(lease, List.of(
                new IndexedChunk(new TextChunk("SUMMARY", null, null, null, "SQL"), vector),
                new IndexedChunk(new TextChunk("OCR", 0, 2000L, 2000L, "《数据结构》与API"), vector)))).isTrue();
        String names = "SELECT display_name FROM knowledge_concepts WHERE user_id=?";
        assertThat(jdbc.queryForList(names, String.class, owner.id())).containsExactlyInAnyOrder("数据结构", "API");
        long concept=graphGet(owner,"/api/v1/concepts?query=api").getBody().at("/items/0/id").asLong();
        var proof=graphGet(owner,"/api/v1/concepts/"+concept+"/segments").getBody().at("/items/0");
        assertThat(proof.path("sourceKind").asText()).isEqualTo("OCR");
        assertThat(proof.path("startMs").asLong()).isEqualTo(2000);
        assertThat(proof.path("endMs").asLong()).isEqualTo(2000);
        assertThat(proof.path("text").asText()).isEqualTo("《数据结构》与API");
        assertThat(proof.path("origin").asText()).isEqualTo("LOCAL");
        assertThat(jdbc.queryForObject("SELECT chunk_ordinal FROM concept_relations WHERE user_id=?", Integer.class, owner.id())).isOne();
        jdbc.update("UPDATE ingestion_jobs SET stage='INDEX_PENDING',next_attempt_at=NOW() WHERE id=?", item.jobId());
        jdbc.update("UPDATE fragments SET status='INDEX_PENDING' WHERE id=?", item.fragmentId());
        ready(item, 10, "API 和 HTTP");
        assertThat(jdbc.queryForList(names, String.class, owner.id())).containsExactlyInAnyOrder("API", "HTTP");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM concept_relations WHERE user_id=?", Integer.class, owner.id())).isEqualTo(4);
    }

    private ResponseEntity<JsonNode> graphGet(Account owner,String path) {
        var headers=new HttpHeaders();
        headers.setBearerAuth(owner.token());
        return http.exchange(path,HttpMethod.GET,new HttpEntity<>(headers),JsonNode.class);
    }

    @Test void graphHttpIsBoundedOwnedAndEvidenceBacked() {
        var owner=login(); var other=login();
        var item=pending(owner,"工具","课程","甲","TECHNOLOGY");
        ready(item,2,"API HTTP SQL");
        var secret=pending(other,"私有","秘密","乙","TECHNOLOGY");
        ready(secret,1,"API HTTP SQL");
        var page=graphGet(owner,"/api/v1/concepts?query=api");
        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page.getHeaders().getCacheControl()).isEqualTo("no-store");
        long focus=page.getBody().at("/items/0/id").asLong();
        assertThat(focus).isPositive();
        assertThat(page.getBody().path("items")).hasSize(1);
        var small=graphGet(owner,"/api/v1/concepts?limit=1").getBody();
        long after=small.path("nextAfter").asLong();
        assertThat(after).isPositive();
        assertThat(graphGet(owner,"/api/v1/concepts?after="+after).getBody().path("items")).hasSize(2);
        var local=graphGet(owner,"/api/v1/graph/"+focus+"?limit=1").getBody();
        assertThat(local.path("nodes")).hasSize(2);
        assertThat(local.path("edges")).hasSize(1);
        assertThat(local.path("truncated").asBoolean()).isTrue();
        var edge=local.at("/edges/0");
        assertThat(edge.path("evidenceCount").asInt()).isEqualTo(2);
        String path="/api/v1/graph/evidence?source="+edge.path("sourceId").asLong()
                +"&target="+edge.path("targetId").asLong()+"&kind=RELATED_TO&limit=1";
        var evidence=graphGet(owner,path).getBody();
        assertThat(evidence.path("truncated").asBoolean()).isTrue();
        assertThat(evidence.at("/items/0/fragmentId").asLong()).isEqualTo(item.fragmentId());
        assertThat(evidence.at("/items/0/text").asText()).isEqualTo("API HTTP SQL");
        assertThat(evidence.at("/items/0/startMs").asLong()).isEqualTo(1000);
        assertThat(graphGet(other,"/api/v1/graph/"+focus).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(graphGet(other,path).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        for(String bad:List.of("/api/v1/concepts?limit=51","/api/v1/concepts?after=-1",
                "/api/v1/graph/"+focus+"?limit=0",path.replace("RELATED_TO","UNKNOWN")))
            assertThat(graphGet(owner,bad).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        graphDeletes.delete(owner.id(),item.fragmentId());
        assertThat(graphGet(owner,"/api/v1/graph/"+focus).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(graphGet(owner,"/api/v1/concepts").getBody().path("items")).isEmpty();
        assertThat(graphGet(other,"/api/v1/concepts").getBody().path("items")).hasSize(3);
    }

    private ResponseEntity<JsonNode> editConcept(Account owner,long id,Map<String,String> body) {
        var headers=new HttpHeaders();headers.setBearerAuth(owner.token());headers.setContentType(MediaType.APPLICATION_JSON);
        return http.exchange("/api/v1/concepts/"+id,HttpMethod.PUT,new HttpEntity<>(body,headers),JsonNode.class);
    }
    private ResponseEntity<JsonNode> aliasConcept(Account owner,long id,String name) {
        var headers=new HttpHeaders();headers.setBearerAuth(owner.token());headers.setContentType(MediaType.APPLICATION_JSON);
        return http.postForEntity("/api/v1/concepts/"+id+"/aliases",new HttpEntity<>(Map.of("name",name),headers),JsonNode.class);
    }
    @Test void correctsConceptsWithOwnedAliasesConflictChecksAndStaleEditProtection() {
        var owner=login();var stranger=login();
        var item=pending(owner,"工具","课程","甲","TECHNOLOGY");ready(item,1,"API HTTP");
        var rows=graphGet(owner,"/api/v1/concepts").getBody().path("items");
        var api=java.util.stream.StreamSupport.stream(rows.spliterator(),false)
                .filter(n->n.path("name").asText().equals("API")).findFirst().orElseThrow();
        long id=api.path("id").asLong();
        var edit=Map.of("expectedName","API","name","应用接口","kind","TERM");
        assertThat(editConcept(stranger,id,edit).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        var result=editConcept(owner,id,edit);
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(result.getBody().path("name").asText()).isEqualTo("应用接口");
        assertThat(editConcept(owner,id,edit).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(editConcept(owner,id,Map.of("expectedName","API","name","旧页面改名","kind","TERM")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(aliasConcept(stranger,id,"秘密").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(aliasConcept(owner,id,"Application Interface").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(aliasConcept(owner,id,"ＡＰＩ").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(aliasConcept(owner,id,"HTTP").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(editConcept(owner,id,Map.of("expectedName","应用接口","name","HTTP","kind","TERM")).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(graphGet(owner,"/api/v1/concepts?query=application").getBody().at("/items/0/id").asLong()).isEqualTo(id);
        assertThat(graphGet(owner,"/api/v1/concepts?query=api").getBody().at("/items/0/name").asText()).isEqualTo("应用接口");
        assertThat(graphGet(owner,"/api/v1/graph/"+id).getBody().path("edges")).hasSize(1);
        for(var bad:List.of(Map.of("expectedName","应用接口","name"," ","kind","TERM"),
                Map.of("expectedName","应用接口","name","接口","kind","BAD"),
                Map.of("expectedName","应用接口","name","x".repeat(129),"kind","TERM")))
            assertThat(editConcept(owner,id,bad).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        jdbc.update("UPDATE ingestion_jobs SET stage='INDEX_PENDING',next_attempt_at=NOW() WHERE id=?",item.jobId());
        jdbc.update("UPDATE fragments SET status='INDEX_PENDING' WHERE id=?",item.fragmentId());
        ready(item,1,"API HTTP");
        assertThat(graphGet(owner,"/api/v1/concepts?query=api").getBody().at("/items/0/id").asLong()).isEqualTo(id);
        assertThat(graphGet(owner,"/api/v1/concepts?query=api").getBody().at("/items/0/name").asText()).isEqualTo("应用接口");
    }

    @Autowired com.fragpicker.knowledge.graph.ConceptMergeService conceptMerges;
    @Autowired org.springframework.transaction.PlatformTransactionManager graphTransactions;
    private ResponseEntity<JsonNode> mergeConcept(Account owner,long source,long target,String from,String to) {
        var headers=new HttpHeaders();headers.setBearerAuth(owner.token());headers.setContentType(MediaType.APPLICATION_JSON);
        return http.postForEntity("/api/v1/concepts/"+source+"/merge",
                new HttpEntity<>(Map.of("targetId",target,"expectedSourceName",from,"expectedTargetName",to),headers),JsonNode.class);
    }
    @Test void mergesOwnedConceptEvidenceWithoutSelfEdgesOrLosingDirectionAndAliases() {
        var owner=login();var foreign=login();
        var item=pending(owner,"工具","课程","甲","TECHNOLOGY");ready(item,2,"API HTTP SQL");
        var secret=pending(foreign,"私有","课程","乙","TECHNOLOGY");ready(secret,1,"API HTTP SQL");
        var ids=jdbc.queryForList("SELECT id,display_name FROM knowledge_concepts WHERE user_id=?",owner.id());
        var named=new java.util.HashMap<String,Long>();
        for(var row:ids) named.put((String)row.get("display_name"),((Number)row.get("id")).longValue());
        long source=named.get("API"),target=named.get("HTTP"),sql=named.get("SQL");
        long outsider=jdbc.queryForObject("SELECT id FROM knowledge_concepts WHERE user_id=? ORDER BY id LIMIT 1",Long.class,foreign.id());
        assertThat(mergeConcept(owner,source,outsider,"API","API").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(mergeConcept(foreign,source,target,"API","HTTP").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(mergeConcept(owner,source,target,"stale","HTTP").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(mergeConcept(owner,source,source,"API","API").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        jdbc.update("""
            INSERT INTO concept_relations(user_id,source_id,target_id,relation_kind,fragment_id,chunk_ordinal,origin)
            VALUES (?,?,?,'PREREQUISITE',?,0,'USER')
            """,owner.id(),sql,source,item.fragmentId());
        var transaction=new org.springframework.transaction.support.TransactionTemplate(graphTransactions);
        transaction.executeWithoutResult(status -> {
            conceptMerges.merge(owner.id(),source,new com.fragpicker.knowledge.graph.ConceptMergeService.Merge(target,"API","HTTP"));
            status.setRollbackOnly();
        });
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_concepts WHERE user_id=?",Integer.class,owner.id())).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT concept_id FROM concept_aliases WHERE user_id=? AND name_key='api'",Long.class,owner.id())).isEqualTo(source);
        var merged=mergeConcept(owner,source,target,"API","HTTP");
        assertThat(merged.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(merged.getBody().path("id").asLong()).isEqualTo(target);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_concepts WHERE user_id=?",Integer.class,owner.id())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM segment_concepts WHERE user_id=?",Integer.class,owner.id())).isEqualTo(4);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM concept_relations WHERE user_id=?",Integer.class,owner.id())).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT target_id FROM concept_relations WHERE user_id=? AND relation_kind='PREREQUISITE'",Long.class,owner.id())).isEqualTo(target);
        assertThat(jdbc.queryForObject("SELECT origin FROM concept_relations WHERE user_id=? AND relation_kind='PREREQUISITE'",String.class,owner.id())).isEqualTo("USER");
        assertThat(graphGet(owner,"/api/v1/concepts?query=api").getBody().at("/items/0/id").asLong()).isEqualTo(target);
        assertThat(graphGet(owner,"/api/v1/graph/"+source).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(graphGet(foreign,"/api/v1/concepts").getBody().path("items")).hasSize(3);
        jdbc.update("UPDATE ingestion_jobs SET stage='INDEX_PENDING',next_attempt_at=NOW() WHERE id=?",item.jobId());
        jdbc.update("UPDATE fragments SET status='INDEX_PENDING' WHERE id=?",item.fragmentId());
        ready(item,1,"API HTTP SQL");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_concepts WHERE user_id=?",Integer.class,owner.id())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM concept_relations WHERE user_id=?",Integer.class,owner.id())).isOne();
        graphDeletes.delete(owner.id(),item.fragmentId());
        assertThat(graphGet(owner,"/api/v1/concepts").getBody().path("items")).isEmpty();
    }

    private ResponseEntity<JsonNode> relationEdit(Account owner,String path,long revision,boolean hidden,String correction,boolean reverse) {
        var headers=new HttpHeaders();headers.setBearerAuth(owner.token());headers.setContentType(MediaType.APPLICATION_JSON);
        var body=new java.util.HashMap<String,Object>();
        body.put("expectedRevision",revision);body.put("hidden",hidden);body.put("correctedKind",correction);body.put("reversed",reverse);
        return http.exchange(path,HttpMethod.PUT,new HttpEntity<>(body,headers),JsonNode.class);
    }
    @Test void relationChoicesHideCorrectRestoreAndSurviveReindexWithOwnedEvidence() {
        var owner=login();var other=login();
        var video=pending(owner,"工具","课程","甲","TECHNOLOGY");ready(video,1,"API HTTP");
        var rows=graphGet(owner,"/api/v1/concepts").getBody().path("items");
        long a=rows.get(0).path("id").asLong(),b=rows.get(1).path("id").asLong();
        String path="/api/v1/graph/preferences?source="+a+"&target="+b+"&kind=RELATED_TO";
        assertThat(graphGet(owner,path).getBody().path("revision").asLong()).isZero();
        assertThat(relationEdit(other,path,0,true,null,false).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(relationEdit(owner,path,0,false,"PART_OF",true).getStatusCode()).isEqualTo(HttpStatus.OK);
        var edge=graphGet(owner,"/api/v1/graph/"+a).getBody().at("/edges/0");
        assertThat(edge.path("sourceId").asLong()).isEqualTo(b);
        assertThat(edge.path("targetId").asLong()).isEqualTo(a);
        assertThat(edge.path("kind").asText()).isEqualTo("PART_OF");
        assertThat(edge.path("originalKind").asText()).isEqualTo("RELATED_TO");
        assertThat(edge.path("originalSourceId").asLong()).isEqualTo(a);
        assertThat(edge.path("revision").asLong()).isEqualTo(1);
        assertThat(graphGet(owner,"/api/v1/graph/evidence?source="+b+"&target="+a+"&kind=PART_OF").getBody().path("items")).hasSize(1);
        assertThat(relationEdit(owner,path,0,true,null,false).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(relationEdit(owner,path,1,true,"PART_OF",true).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(graphGet(owner,"/api/v1/graph/"+a).getBody().path("edges")).isEmpty();
        assertThat(graphGet(owner,"/api/v1/graph/evidence?source="+b+"&target="+a+"&kind=PART_OF").getBody().path("items")).isEmpty();
        jdbc.update("UPDATE ingestion_jobs SET stage='INDEX_PENDING',next_attempt_at=NOW() WHERE id=?",video.jobId());
        jdbc.update("UPDATE fragments SET status='INDEX_PENDING' WHERE id=?",video.fragmentId());
        ready(video,1,"API HTTP");
        assertThat(graphGet(owner,path).getBody().path("hidden").asBoolean()).isTrue();
        assertThat(graphGet(owner,"/api/v1/graph/"+a).getBody().path("edges")).isEmpty();
        assertThat(relationEdit(owner,path,2,false,null,false).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(graphGet(owner,"/api/v1/graph/"+a).getBody().at("/edges/0/kind").asText()).isEqualTo("RELATED_TO");
        assertThat(relationEdit(owner,path,3,false,null,true).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(relationEdit(owner,path,3,false,"BAD",false).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        graphDeletes.delete(owner.id(),video.fragmentId());
        assertThat(graphGet(owner,path).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test void conceptMergePreservesHiddenCorrectedRelationOrientationAndRejectsConflicts() {
        var owner=login();
        var item=pending(owner,"工具","课程","甲","TECHNOLOGY");ready(item,1,"API HTTP SQL");
        var rows=graphGet(owner,"/api/v1/concepts").getBody().path("items");
        long a=rows.get(0).path("id").asLong(),b=rows.get(1).path("id").asLong(),c=rows.get(2).path("id").asLong();
        String ab="/api/v1/graph/preferences?source="+a+"&target="+b+"&kind=RELATED_TO";
        String bc="/api/v1/graph/preferences?source="+b+"&target="+c+"&kind=RELATED_TO";
        assertThat(relationEdit(owner,ab,0,true,"PART_OF",false).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(relationEdit(owner,bc,0,false,null,false).getStatusCode()).isEqualTo(HttpStatus.OK);
        // A -> C would map A-B onto canonical B-C, reversing its corrected directed meaning.
        assertThat(mergeConcept(owner,a,c,"API","SQL").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(graphGet(owner,"/api/v1/graph/"+a).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(graphGet(owner,ab).getBody().path("revision").asLong()).isEqualTo(1);
        assertThat(relationEdit(owner,bc,1,true,"PART_OF",true).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(mergeConcept(owner,a,c,"API","SQL").getStatusCode()).isEqualTo(HttpStatus.OK);
        var preference=graphGet(owner,bc).getBody();
        assertThat(preference.path("hidden").asBoolean()).isTrue();
        assertThat(preference.path("reversed").asBoolean()).isTrue();
        assertThat(preference.path("correctedKind").asText()).isEqualTo("PART_OF");
        assertThat(preference.path("revision").asLong()).isEqualTo(3);
        assertThat(relationEdit(owner,bc,2,false,null,false).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(graphGet(owner,"/api/v1/graph/"+b).getBody().path("edges")).isEmpty();
        assertThat(relationEdit(owner,bc,3,false,"PART_OF",true).getStatusCode()).isEqualTo(HttpStatus.OK);
        var effective=graphGet(owner,"/api/v1/graph/"+b).getBody().at("/edges/0");
        assertThat(effective.path("sourceId").asLong()).isEqualTo(c);
        assertThat(effective.path("targetId").asLong()).isEqualTo(b);
        assertThat(graphGet(owner,"/api/v1/graph/evidence?source="+c+"&target="+b+"&kind=PART_OF").getBody().path("items")).hasSize(1);
    }

    @Test void listsHiddenRelationsWithOwnedKeysetCursorAndRestorePath() {
        var owner=login();var foreign=login();
        var video=pending(owner,"工具","课程","甲","TECHNOLOGY");ready(video,1,"API HTTP SQL");
        var rows=graphGet(owner,"/api/v1/concepts").getBody().path("items");
        long a=rows.get(0).path("id").asLong(),b=rows.get(1).path("id").asLong(),c=rows.get(2).path("id").asLong();
        for(long target:List.of(b,c)) {
            String path="/api/v1/graph/preferences?source="+a+"&target="+target+"&kind=RELATED_TO";
            assertThat(relationEdit(owner,path,0,true,null,false).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        String hidden="/api/v1/graph/preferences/hidden?focus="+a+"&limit=1";
        assertThat(graphGet(foreign,hidden).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        var first=graphGet(owner,hidden);
        assertThat(first.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(first.getBody().path("items")).hasSize(1);
        assertThat(first.getBody().at("/items/0/sourceName").asText()).isEqualTo("API");
        var next=first.getBody().path("next");
        String after="&afterSource="+next.path("source").asLong()+"&afterTarget="+next.path("target").asLong()+"&afterKind="+next.path("kind").asText();
        var second=graphGet(owner,hidden+after).getBody();
        assertThat(second.path("items")).hasSize(1);
        assertThat(second.at("/items/0/originalTargetId").asLong()).isEqualTo(c);
        assertThat(second.path("next").isNull()).isTrue();
        var row=first.getBody().at("/items/0");
        String restore="/api/v1/graph/preferences?source="+row.path("originalSourceId").asLong()
                +"&target="+row.path("originalTargetId").asLong()+"&kind="+row.path("originalKind").asText();
        assertThat(relationEdit(owner,restore,row.path("revision").asLong(),false,null,false).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(graphGet(owner,hidden).getBody().at("/items/0/originalTargetId").asLong()).isEqualTo(c);
        assertThat(graphGet(owner,hidden).getBody().path("next").isNull()).isTrue();
        for(String bad:List.of(hidden+"&afterSource=-1",hidden+"&afterTarget=1",hidden+"&afterKind=BAD",
                "/api/v1/graph/preferences/hidden?focus="+a+"&limit=51"))
            assertThat(graphGet(owner,bad).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        graphDeletes.delete(owner.id(),video.fragmentId());
        assertThat(graphGet(owner,hidden).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test void conceptMentionsPageOwnedTimedOriginalsIncludingNodesWithoutRelations() {
        var owner=login();var other=login();
        var first=pending(owner,"工具","第一课","甲","TECHNOLOGY");ready(first,2,"API");
        var second=pending(owner,"工具","第二课","乙","TECHNOLOGY");ready(second,1,"API");
        var foreign=pending(other,"私有","秘密课","丙","TECHNOLOGY");ready(foreign,1,"API");
        long id=graphGet(owner,"/api/v1/concepts?query=api").getBody().at("/items/0/id").asLong();
        assertThat(graphGet(owner,"/api/v1/graph/"+id).getBody().path("edges")).isEmpty();
        String path="/api/v1/concepts/"+id+"/segments?limit=1";
        var page=graphGet(owner,path);
        assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(page.getHeaders().getCacheControl()).isEqualTo("no-store");
        var row=page.getBody().at("/items/0");
        assertThat(row.path("fragmentId").asLong()).isEqualTo(first.fragmentId());
        assertThat(row.path("ordinal").asInt()).isZero();
        assertThat(row.path("title").asText()).isEqualTo("第一课");
        assertThat(row.path("text").asText()).isEqualTo("API");
        assertThat(row.path("sourceKind").asText()).isEqualTo("TRANSCRIPT");
        assertThat(row.path("startMs").asLong()).isEqualTo(1000);
        assertThat(row.path("endMs").asLong()).isEqualTo(2000);
        var cursor=page.getBody().path("next");
        var next=graphGet(owner,path+"&afterFragment="+cursor.path("fragmentId").asLong()+"&afterOrdinal="+cursor.path("ordinal").asInt()).getBody();
        assertThat(next.at("/items/0/ordinal").asInt()).isEqualTo(1);
        cursor=next.path("next");
        var last=graphGet(owner,path+"&afterFragment="+cursor.path("fragmentId").asLong()+"&afterOrdinal="+cursor.path("ordinal").asInt()).getBody();
        assertThat(last.at("/items/0/fragmentId").asLong()).isEqualTo(second.fragmentId());
        assertThat(last.path("next").isNull()).isTrue();
        assertThat(graphGet(other,path).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        for(String bad:List.of(path+"&afterFragment=-1",path+"&afterOrdinal=0",path+"&afterFragment="+first.fragmentId(),
                "/api/v1/concepts/"+id+"/segments?limit=51"))
            assertThat(graphGet(owner,bad).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        graphDeletes.delete(owner.id(),first.fragmentId());
        assertThat(graphGet(owner,path).getBody().at("/items/0/fragmentId").asLong()).isEqualTo(second.fragmentId());
        graphDeletes.delete(owner.id(),second.fragmentId());
        assertThat(graphGet(owner,path).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    @Test void relatedConceptToolReadsOwnedGraphAndRespectsHiddenEdgesWithoutWriting() throws Exception {
        var owner=login();var foreign=login();
        var video=pending(owner,"工具","课程","甲","TECHNOLOGY");ready(video,1,"API HTTP");
        var secret=pending(foreign,"私有","秘密","乙","TECHNOLOGY");ready(secret,1,"API HTTP");
        var tool=tools.bind(new com.fragpicker.auth.CurrentUser(owner.id()));
        var listing=json.readTree(tool.findRelatedConcepts("API",null));
        assertThat(listing.path("scope").asText()).isEqualTo("OWNED_LOCAL_GRAPH");
        long id=listing.at("/data/items/0/id").asLong();
        assertThat(id).isPositive();
        var local=json.readTree(tool.findRelatedConcepts(null,id));
        assertThat(local.at("/data/edges")).hasSize(1);
        var edge=local.at("/data/edges/0");
        String preference="/api/v1/graph/preferences?source="+edge.path("originalSourceId").asLong()
            +"&target="+edge.path("originalTargetId").asLong()+"&kind="+edge.path("originalKind").asText();
        assertThat(relationEdit(owner,preference,0,true,null,false).getStatusCode()).isEqualTo(HttpStatus.OK);
        var hidden=json.readTree(tool.findRelatedConcepts(null,id));
        assertThat(hidden.at("/data/edges")).isEmpty();
        assertThat(tool.findRelatedConcepts("API",null)).contains("TOOL_LIMIT_REACHED");
        assertThat(tool.cards()).isEmpty();
        var outsider=tools.bind(new com.fragpicker.auth.CurrentUser(foreign.id()));
        assertThat(outsider.findRelatedConcepts(null,id)).contains("CONCEPT_NOT_FOUND");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM concept_relation_preferences WHERE user_id=?",Integer.class,owner.id())).isOne();
        assertThat(listing.toString()).doesNotContain("embedding","sha256","私有","秘密","media?");
    }

    @Test void graphDomainFilterScopesNodesCountsRelationsAndOriginalEvidence() {
        var owner=login();var foreign=login();
        var lesson=pending(owner,"学习","数学课","甲","LEARNING");ready(lesson,1,"API HTTP");
        var tech=pending(owner,"技术","开发课","乙","TECHNOLOGY");ready(tech,1,"API HTTP SQL");
        ready(pending(foreign,"私有","秘密课","丙","LEARNING"),1,"API HTTP SQL");
        var all=graphGet(owner,"/api/v1/concepts?query=api").getBody();
        long id=all.at("/items/0/id").asLong();
        assertThat(all.at("/items/0/segments").asLong()).isEqualTo(2);
        var scoped=graphGet(owner,"/api/v1/concepts?domain=LEARNING").getBody().path("items");
        assertThat(scoped).hasSize(2);
        assertThat(graphGet(owner,"/api/v1/concepts?query=sql&domain=LEARNING").getBody().path("items")).isEmpty();
        var local=graphGet(owner,"/api/v1/graph/"+id+"?domain=LEARNING").getBody();
        assertThat(local.path("nodes")).hasSize(2);
        assertThat(local.at("/nodes/0/segments").asLong()).isEqualTo(1);
        assertThat(local.at("/edges/0/evidenceCount").asLong()).isEqualTo(1);
        var edge=local.at("/edges/0");
        String evidence="/api/v1/graph/evidence?source="+edge.path("sourceId").asLong()+"&target="+edge.path("targetId").asLong()+"&kind=RELATED_TO";
        assertThat(graphGet(owner,evidence).getBody().path("items")).hasSize(2);
        assertThat(graphGet(owner,evidence+"&domain=LEARNING").getBody().at("/items/0/fragmentId").asLong()).isEqualTo(lesson.fragmentId());
        var mentions=graphGet(owner,"/api/v1/concepts/"+id+"/segments?domain=TECHNOLOGY").getBody();
        assertThat(mentions.path("items")).hasSize(1);
        assertThat(mentions.at("/items/0/title").asText()).isEqualTo("开发课");
        assertThat(graphGet(foreign,"/api/v1/graph/"+id+"?domain=LEARNING").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        for(String path:List.of("/api/v1/concepts?domain=BAD","/api/v1/graph/"+id+"?domain=BAD",
                evidence+"&domain=BAD","/api/v1/concepts/"+id+"/segments?domain=BAD"))
            assertThat(graphGet(owner,path).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private SubmissionResponse pending(Account owner, String summary, String title, String author, String category) {
        var item = submissions.submit(owner.id(), UUID.randomUUID().toString(), new SubmissionRequest("https://b23.tv/" + UUID.randomUUID() + "/", null));
        jdbc.update("UPDATE ingestion_jobs SET stage = 'INDEX_PENDING' WHERE id = ?", item.jobId()); jdbc.update("UPDATE fragments SET status = 'INDEX_PENDING' WHERE id = ?", item.fragmentId());
        knowledge.insert(item.fragmentId(), owner.id(), 2000, summary, "[]");
        jdbc.update("UPDATE fragment_knowledge SET enriched_summary = ?, bullet_points = JSON_ARRAY(?), categories = JSON_ARRAY(?), enrichment_model = 'test-model', enriched_at = UTC_TIMESTAMP(3) WHERE fragment_id = ?", summary, summary, category, item.fragmentId());
        jdbc.update("INSERT INTO fragment_video_metadata (fragment_id, user_id, title, video_url, author_name, parsed_at) VALUES (?, ?, ?, 'https://example.com/test-only.mp4', ?, UTC_TIMESTAMP(3))", item.fragmentId(), owner.id(), title, author); return item;
    }
    private void ready(SubmissionResponse item, int count, String content) {
        var lease = indexes.claim().orElseThrow(); assertThat(lease.fragmentId()).isEqualTo(item.fragmentId()); float[] unit = new float[512]; unit[0] = 1;
        var chunks = new ArrayList<IndexedChunk>(); for (int i = 0; i < count; i++) chunks.add(new IndexedChunk(new TextChunk("TRANSCRIPT", i, 1000L, 2000L, content), VectorCodec.encode(unit)));
        indexes.complete(lease, chunks);
    }
    private ResponseEntity<JsonNode> post(Account owner, Map<String, ?> body) {
        var headers = new HttpHeaders(); headers.setBearerAuth(owner.token()); headers.setContentType(MediaType.APPLICATION_JSON);
        return http.postForEntity("/api/v1/fragments/search", new HttpEntity<>(body, headers), JsonNode.class);
    }
    private Account login() {
        var credentials = Map.of("username", "search_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16), "password", "Integration-password-123");
        var registered = http.postForEntity("/api/v1/auth/register", credentials, JsonNode.class); assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id = registered.getBody().path("id").asLong(); owned.add(id);
        var login = http.postForEntity("/api/v1/auth/login", credentials, JsonNode.class); assertThat(login.getStatusCode()).isEqualTo(HttpStatus.OK); return new Account(id, login.getBody().path("accessToken").asText());
    }
    private record Account(long id, String token) { }
}

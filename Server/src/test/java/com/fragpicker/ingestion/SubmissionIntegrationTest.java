package com.fragpicker.ingestion;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named = "DB_TEST_URL", matches = ".+")
class SubmissionIntegrationTest {
    @Autowired private TestRestTemplate http;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private ObjectMapper json;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("DB_TEST_URL"));
        registry.add("spring.datasource.username", () -> System.getenv("DB_TEST_USERNAME"));
        registry.add("spring.datasource.password", () -> System.getenv("DB_TEST_PASSWORD"));
    }

    @Test
    void persistsRecordAndJobTogetherAndReplaysTheSameRequest() throws Exception {
        var user = account();
        var key = UUID.randomUUID().toString();
        var response = submit(user.token(), key, "课程 https://v.douyin.com/example/", "想学导数");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        JsonNode result = json.readTree(response.getBody());
        long id = result.path("fragmentId").asLong();
        assertThat(result.path("status").asText()).isEqualTo("QUEUED");
        assertThat(result.path("businessDate").asText()).isEqualTo(LocalDate.now(ZoneId.of("Asia/Shanghai")).toString());
        assertThat(result.path("duplicate").asBoolean()).isFalse();
        assertThat(jdbc.queryForObject("SELECT note FROM fragments WHERE id = ? AND user_id = ?", String.class, id, user.id())).isEqualTo("想学导数");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ingestion_jobs WHERE fragment_id = ? AND user_id = ?", Integer.class, id, user.id())).isEqualTo(1);
        assertThat(submit(user.token(), key.toUpperCase(), "https://v.douyin.com/example/#view", "想学导数").getBody()).isEqualTo(response.getBody());
        var conflict = submit(user.token(), key, "https://v.douyin.com/different/", "想学导数");
        assertThat(conflict.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(conflict.getBody()).contains("IDEMPOTENCY_CONFLICT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragments WHERE user_id = ?", Integer.class, user.id())).isEqualTo(1);
    }

    @Test
    void deduplicatesPerUserAndDoesNotReplaceOriginalNoteOrDate() throws Exception {
        var firstUser = account();
        var secondUser = account();
        String link = "https://www.bilibili.com/video/example/";
        var first = json.readTree(submit(firstUser.token(), UUID.randomUUID().toString(), link, "原始备注").getBody());
        var duplicate = json.readTree(submit(firstUser.token(), UUID.randomUUID().toString(), link, "后来的备注").getBody());
        var separate = json.readTree(submit(secondUser.token(), UUID.randomUUID().toString(), link, "另一个用户").getBody());
        assertThat(duplicate.path("duplicate").asBoolean()).isTrue();
        assertThat(duplicate.path("fragmentId").asLong()).isEqualTo(first.path("fragmentId").asLong());
        assertThat(separate.path("fragmentId").asLong()).isNotEqualTo(first.path("fragmentId").asLong());
        assertThat(jdbc.queryForObject("SELECT note FROM fragments WHERE id = ?", String.class, first.path("fragmentId").asLong())).isEqualTo("原始备注");
    }

    @Test
    void concurrentSubmissionsCreateOneJobAndOneIdempotencyRecord() throws Exception {
        var user = account();
        String key = UUID.randomUUID().toString();
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> submit(user.token(), key, "https://xhslink.com/example", ""));
            var second = executor.submit(() -> submit(user.token(), key, "https://xhslink.com/example", ""));
            assertThat(first.get().getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
            assertThat(second.get().getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragments WHERE user_id = ?", Integer.class, user.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ingestion_jobs WHERE user_id = ?", Integer.class, user.id())).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM submission_requests WHERE user_id = ?", Integer.class, user.id())).isEqualTo(1);
    }

    @Test
    void rollsBackTheFragmentWhenJobInsertionFails() {
        var user = account();
        String trigger = "reject_job_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("CREATE TRIGGER " + trigger + " BEFORE INSERT ON ingestion_jobs FOR EACH ROW BEGIN "
                + "IF NEW.user_id = " + user.id() + " THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Test job failure'; END IF; END");
        try {
            var failed = submit(user.token(), UUID.randomUUID().toString(), "https://www.douyin.com/video/99999999", "测试事务", Map.of("kind", "EXAM"));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragment_platform_keys WHERE user_id=?", Integer.class, user.id())).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM collection_intents WHERE user_id = ?", Integer.class, user.id())).isZero();
            assertThat(failed.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragments WHERE user_id = ?", Integer.class, user.id())).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ingestion_jobs WHERE user_id = ?", Integer.class, user.id())).isZero();
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM submission_requests WHERE user_id = ?", Integer.class, user.id())).isZero();
        } finally { jdbc.execute("DROP TRIGGER " + trigger); }
    }

    @Test
    void rejectsMissingAuthenticationInvalidKeyAndUnsupportedLinksWithoutWritingRows() {
        var unauthenticated = http.postForEntity("/api/v1/fragments", Map.of("shareText", "https://v.douyin.com/a"), String.class);
        assertThat(unauthenticated.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        var user = account();
        assertThat(submit(user.token(), "bad-key", "https://v.douyin.com/a", "").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(submit(user.token(), UUID.randomUUID().toString(), "http://127.0.0.1/private", "").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragments WHERE user_id = ?", Integer.class, user.id())).isZero();
    }

    @Test void savesIntentOnceAndPreservesSubsequentEditsOnRetryOrDuplicate() throws Exception {
        var owner = account();
        String key = UUID.randomUUID().toString();
        String url = "https://b23.tv/intent";
        var choice = Map.of("kind", "CUSTOM", "customLabel", " 期末复习 ");
        var first = submit(owner.token(), key, url, "导数", choice);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        long id = json.readTree(first.getBody()).path("fragmentId").asLong();
        String path = "/" + id;
        var saved = intent(owner, path, null).getBody();
        assertThat(saved.path("customLabel").asText()).isEqualTo("期末复习");
        assertThat(saved.path("revision").asLong()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT note FROM fragments WHERE id=?", String.class, id)).isEqualTo("导数");
        assertThat(submit(owner.token(), key, url, "导数", Map.of("kind","CUSTOM","customLabel","其他"))
                .getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(submit(owner.token(), key, url, "导数").getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        var changed = intent(owner, path, Map.of("kind","PROJECT","revision",1));
        assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(submit(owner.token(), key, url, "导数", Map.of("kind","CUSTOM","customLabel","期末复习"))
                .getBody()).isEqualTo(first.getBody());
        var duplicate = submit(owner.token(), UUID.randomUUID().toString(), url, "", Map.of("kind","EXAM"));
        assertThat(json.readTree(duplicate.getBody()).path("duplicate").asBoolean()).isTrue();
        assertThat(intent(owner, path, null).getBody()).isEqualTo(changed.getBody());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ingestion_jobs WHERE user_id=?", Integer.class, owner.id())).isOne();
    }

    @Test void rejectsInvalidIntentBeforeReservingKeyAndAcceptsLegacyRetry() {
        var owner = account();
        String key = UUID.randomUUID().toString();
        String url = "https://b23.tv/legacy";
        for (var choice : java.util.List.of(Map.of("kind","CUSTOM"), Map.of("kind","EXAM","customLabel","x"),
                Map.of("kind","CUSTOM","customLabel","字".repeat(81)), Map.of("kind","UNKNOWN"))) {
            assertThat(submit(owner.token(), key, url, "", choice).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragments WHERE user_id=?", Integer.class, owner.id())).isZero();
        var saved = submit(owner.token(), key, url, "");
        assertThat(saved.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        assertThat(submit(owner.token(), key, url, "", Map.of("kind","NONE")).getBody()).isEqualTo(saved.getBody());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM collection_intents WHERE user_id=?", Integer.class, owner.id())).isZero();
    }

    private static final String MATCHES = "/api/v1/similarities/";

    private ResponseEntity<JsonNode> resources(Account owner, long id) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        return http.exchange(MATCHES + id + "/resources", HttpMethod.GET, new HttpEntity<>(headers), JsonNode.class);
    }

    private ResponseEntity<JsonNode> preview(Account owner, String link) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(owner.token());
        return http.postForEntity(MATCHES + "preview",
                new HttpEntity<>(Map.of("shareText", link, "userId", -1), headers), JsonNode.class);
    }

    private long saveLink(Account owner, String url) throws Exception {
        var response = submit(owner.token(), UUID.randomUUID().toString(), url, "");
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);
        return json.readTree(response.getBody()).path("fragmentId").asLong();
    }

    @Test void preflightSeparatesPartsAndTrackingParametersWithoutWritingOrFollowingLinks() throws Exception {
        var owner = account();
        var other = account();
        String original = "https://www.bilibili.com/video/BV1GJ411x7h7";
        long id = saveLink(owner, original);
        var exact = preview(owner, original);
        assertThat(exact.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(exact.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(exact.getBody().at("/items/0/sameLink").asBoolean()).isTrue();
        assertThat(exact.getBody().at("/items/0/samePlatformResource").asBoolean()).isTrue();
        String alias = "https://m.bilibili.com/video/BV1GJ411x7h7/?p=1&tracking=private";
        var before = preview(owner, alias).getBody();
        assertThat(before.at("/items/0/fragmentId").asLong()).isEqualTo(id);
        assertThat(before.at("/items/0/sameLink").asBoolean(true)).isFalse();
        assertThat(before.at("/items/0/samePlatformResource").asBoolean()).isTrue();
        assertThat(preview(other, original).getBody().path("items")).isEmpty();
        for (String suffix : java.util.List.of("?p=2", "?p=1&p=2", "?p=bad", "?%70=2", "/extra")) {
            assertThat(preview(owner, original + suffix).getBody().path("items")).isEmpty();
        }
        assertThat(preview(owner, "https://b23.tv/BV1GJ411x7h7").getBody().path("items")).isEmpty();
        assertThat(preview(owner, "not a link").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ingestion_jobs WHERE user_id=?", Integer.class, owner.id())).isOne();
        long second = saveLink(owner, alias);
        assertThat(second).isNotEqualTo(id);
        assertThat(resources(other, second).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(resources(owner, second).getBody().at("/items/0/fragmentId").asLong()).isEqualTo(id);
        saveLink(owner, "https://www.iesdouyin.com/share/video/1234567890/");
        assertThat(preview(owner, "https://www.douyin.com/video/1234567890").getBody().path("items")).hasSize(1);
        saveLink(owner, "https://www.xiaohongshu.com/explore/abcdef123456789012345678");
        assertThat(preview(owner, "https://www.xiaohongshu.com/discovery/item/abcdef123456789012345678")
                .getBody().path("items")).hasSize(1);
    }

    @Test void fileMatchIgnoresCoverAndForeignFilesAndNeverReturnsStorageIdentifiers() throws Exception {
        var owner = account();
        var other = account();
        long original = saveLink(owner, "https://b23.tv/file1");
        long copy = saveLink(owner, "https://b23.tv/file2");
        long cover = saveLink(owner, "https://b23.tv/cover");
        long foreign = saveLink(other, "https://b23.tv/file3");
        for (long id : new long[]{original, copy, cover, foreign}) {
            jdbc.update("""
                    INSERT INTO fragment_stored_media(fragment_id,user_id,kind,bucket,object_key,size_bytes,sha256,content_type,stored_at)
                    VALUES (?,?,?,'test-bucket',?,1000,REPEAT('a',64),'video/mp4',NOW())
                    """, id, id == foreign ? other.id() : owner.id(), id == cover ? "COVER" : "VIDEO", "private-key-" + id);
        }
        var result = resources(owner, original).getBody();
        assertThat(result.path("items")).hasSize(1);
        assertThat(result.at("/items/0/fragmentId").asLong()).isEqualTo(copy);
        assertThat(result.at("/items/0/sameFile").asBoolean()).isTrue();
        assertThat(result.at("/items/0/samePlatformResource").asBoolean(true)).isFalse();
        assertThat(result.toString()).doesNotContain("private-key", "test-bucket", "aaaaaa", "https://");
        assertThat(resources(owner, cover).getBody().path("items")).isEmpty();
    }

    private static final String INTENTS = "/api/v1/collection-intents";
    private ResponseEntity<JsonNode> intent(Account user, String suffix, Map<String, ?> edit) {
        var headers = new HttpHeaders();
        headers.setBearerAuth(user.token());
        return http.exchange(INTENTS + suffix, edit == null ? HttpMethod.GET : HttpMethod.PUT,
                new HttpEntity<>(edit, headers), JsonNode.class);
    }

    @Test void editsAndPaginatesOwnedIntentsWithoutChangingOriginalNotesOrJobs() throws Exception {
        var owner = account();
        var other = account();
        long a = json.readTree(submit(owner.token(), UUID.randomUUID().toString(),
                "https://b23.tv/intentA", "原始备注").getBody()).path("fragmentId").asLong();
        long b = json.readTree(submit(owner.token(), UUID.randomUUID().toString(),
                "https://b23.tv/intentB", "").getBody()).path("fragmentId").asLong();
        String path = "/" + a;
        assertThat(http.getForEntity(INTENTS + path, String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        var initial = intent(owner, path, null);
        assertThat(initial.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(initial.getBody().path("kind").asText()).isEqualTo("NONE");
        assertThat(initial.getBody().path("revision").asLong(-1)).isZero();
        assertThat(intent(owner, "?kind=NONE", null).getBody().path("items")).hasSize(2);
        var custom = Map.of("kind", "CUSTOM", "customLabel", "  竞赛%_答辩  ", "revision", 0, "userId", other.id());
        assertThat(intent(other, path, custom).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(intent(other, path, null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        var saved = intent(owner, path, custom);
        assertThat(saved.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(saved.getBody().path("customLabel").asText()).isEqualTo("竞赛%_答辩");
        assertThat(intent(owner, path, custom).getBody().path("revision").asLong()).isEqualTo(1);
        assertThat(intent(owner, "/" + b, Map.of("kind", "EXAM", "revision", 0)).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(intent(other, "?userId=" + owner.id(), null).getBody().path("items")).isEmpty();
        var page = intent(owner, "?limit=1", null).getBody();
        assertThat(page.at("/items/0/fragmentId").asLong()).isEqualTo(b);
        assertThat(page.path("nextBefore").asLong()).isEqualTo(b);
        assertThat(intent(owner, "?before=" + b, null).getBody().at("/items/0/fragmentId").asLong()).isEqualTo(a);
        assertThat(intent(owner, "?kind=EXAM", null).getBody().path("items")).hasSize(1);
        assertThat(intent(owner, "?keyword=答辩", null).getBody().at("/items/0/fragmentId").asLong()).isEqualTo(a);
        assertThat(intent(owner, "?keyword=_答错", null).getBody().path("items")).isEmpty();
        assertThat(intent(owner, path, Map.of("kind", "NONE", "revision", 1)).getBody().path("revision").asLong()).isEqualTo(2);
        assertThat(intent(owner, path, custom).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(intent(owner, "", null).getBody().path("items")).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT note FROM fragments WHERE id=?", String.class, a)).isEqualTo("原始备注");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM ingestion_jobs WHERE user_id=?", Integer.class, owner.id())).isEqualTo(2);
    }

    @Test void intentValidationAndConcurrentFirstWrites() throws Exception {
        var owner = account();
        String path = "/" + json.readTree(submit(owner.token(), UUID.randomUUID().toString(),
                "https://b23.tv/intentC", "").getBody()).path("fragmentId").asLong();
        for (String kind : java.util.List.of("UNKNOWN", "EXAM", "CUSTOM")) {
            assertThat(intent(owner, path, Map.of("kind", kind, "revision", 0, "customLabel",
                    kind.equals("CUSTOM") ? "学".repeat(81) : "额外文字")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        assertThat(intent(owner, path, Map.of("kind","CUSTOM","revision",0)).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(intent(owner, "?limit=51", null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> intent(owner, path, Map.of("kind","PROJECT","revision",0)).getStatusCode());
            var two = pool.submit(() -> intent(owner, path, Map.of("kind","EXAM","revision",0)).getStatusCode());
            assertThat(java.util.List.of(one.get(), two.get())).containsExactlyInAnyOrder(HttpStatus.OK, HttpStatus.CONFLICT);
        }
        assertThat(intent(owner, path, null).getBody().path("revision").asLong()).isEqualTo(1);
    }

    private ResponseEntity<String> submit(String token, String key, String share, String note) {
        return submit(token, key, share, note, null);
    }

    private ResponseEntity<String> submit(String token, String key, String share, String note, Map<String,String> choice) {
        var body = new java.util.HashMap<String, Object>();
        body.put("shareText", share);
        body.put("note", note);
        body.put("userId", -1);
        if (choice != null) body.put("intent", choice);
        var headers = new HttpHeaders();
        headers.setBearerAuth(token); headers.setContentType(MediaType.APPLICATION_JSON); headers.set("Idempotency-Key", key);
        return http.postForEntity("/api/v1/fragments", new HttpEntity<>(body, headers), String.class);
    }

    private Account account() {
        var username = "feed_" + UUID.randomUUID().toString().replace("-", "").substring(0, 18);
        var credentials = Map.of("username", username, "password", "Integration-password-123");
        assertThat(http.postForEntity("/api/v1/auth/register", credentials, String.class).getStatusCode()).isEqualTo(HttpStatus.CREATED);
        var response = http.postForEntity("/api/v1/auth/login", credentials, JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        return new Account(response.getBody().path("user").path("id").asLong(), response.getBody().path("accessToken").asText());
    }

    private record Account(long id, String token) { }
}

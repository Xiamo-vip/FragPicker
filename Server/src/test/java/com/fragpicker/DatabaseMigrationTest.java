package com.fragpicker;

import com.fragpicker.user.UserAccount;
import com.fragpicker.user.UserAccountMapper;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named = "DB_TEST_URL", matches = ".+")
@Transactional
class DatabaseMigrationTest {
    @Autowired private UserAccountMapper users;
    @Autowired private Flyway flyway;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private com.zaxxer.hikari.HikariDataSource dataSource;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("DB_TEST_URL"));
        registry.add("spring.datasource.username", () -> System.getenv("DB_TEST_USERNAME"));
        registry.add("spring.datasource.password", () -> System.getenv("DB_TEST_PASSWORD"));
    }

    @Test
    void migratesEmptyMySqlAndSecondMigrationIsNoOp() {
        assertThat(dataSource.getMaximumPoolSize()).isEqualTo(4);
        assertThat(dataSource.getMinimumIdle()).isZero();
        // An explicit release gate, not "whatever migrations happen to resolve today".
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("58");
        assertThat(java.util.Arrays.stream(flyway.info().applied())
                .map(info -> info.getVersion().toString()).toList())
                .containsExactlyElementsOf(java.util.stream.IntStream.rangeClosed(1, 58)
                        .mapToObj(String::valueOf).toList());
        assertThat(flyway.info().pending()).isEmpty();
        flyway.validate();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(DISTINCT index_name) FROM information_schema.statistics WHERE table_schema=DATABASE() AND index_name IN ('ix_review_recap_date','ix_segment_recap_date')",Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables "
                + "WHERE table_schema = DATABASE() AND table_name IN ('users', 'refresh_tokens')", Integer.class))
                .isEqualTo(2);
        assertThat(jdbc.queryForList("""
                SELECT column_name FROM information_schema.columns WHERE table_schema = DATABASE()
                AND table_name = 'fragment_knowledge' AND column_name IN ('display_title', 'introduction') AND is_nullable = 'YES'
                ORDER BY column_name
                """, String.class)).containsExactly("display_title", "introduction");
    }

    @Test
    void mapperRoundTripsChineseMetadataAndDatabaseDefaults() {
        var user = account("Test_User", "test_user");
        assertThat(users.insert(user)).isEqualTo(1);
        var stored = users.selectById(user.getId());
        assertThat(stored.getUsername()).isEqualTo("Test_User");
        assertThat(stored.getBusinessZone()).isEqualTo("Asia/Shanghai");
        assertThat(stored.getEnabled()).isTrue();
        assertThat(stored.getTokenVersion()).isZero();
        assertThat(stored.getCreatedAt()).isNotNull();
    }

    @Test
    void enforcesNormalizedUsernameUniqueness() {
        users.insert(account("First", "unique_name"));
        assertThatThrownBy(() -> users.insert(account("Second", "unique_name")))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void upgradesExistingMediaAndKnowledgeWithoutLosingOwnerStageOrOriginalContent() throws Exception {
        String schema = "fragpicker_upgrade_" + java.util.UUID.randomUUID().toString().replace("-", "");
        String original = System.getenv("DB_TEST_URL"); int query = original.indexOf('?');
        String address = query < 0 ? original : original.substring(0, query);
        String url = address.substring(0, address.lastIndexOf('/') + 1) + schema + (query < 0 ? "" : original.substring(query));
        String username = System.getenv("DB_TEST_USERNAME"), password = System.getenv("DB_TEST_PASSWORD");
        try (var admin = java.sql.DriverManager.getConnection(original, username, password); var ddl = admin.createStatement()) {
            ddl.execute("CREATE DATABASE " + schema + " CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            try {
                Flyway.configure().dataSource(url, username, password).target("4").load().migrate();
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement()) {
                    statement.execute("INSERT INTO users (id, username, username_normalized, password_hash) VALUES (1, 'upgrade', 'upgrade', 'test-placeholder')");
                    statement.execute("INSERT INTO fragments (id, user_id, source_url, source_hash, source_host, business_date, business_zone, status, created_at) VALUES (1, 1, 'https://b23.tv/test', REPEAT('a', 64), 'b23.tv', '2026-10-06', 'Asia/Shanghai', 'TRANSCRIPTION_PENDING', UTC_TIMESTAMP(3))");
                    statement.execute("INSERT INTO ingestion_jobs (id, fragment_id, user_id, stage, attempt_count, media_attempt_count, next_attempt_at, created_at) VALUES (1, 1, 1, 'TRANSCRIPTION_PENDING', 2, 1, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))");
                }
                assertThat(Flyway.configure().dataSource(url, username, password).target("5").load().migrate().migrationsExecuted).isEqualTo(1);
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement();
                     var row = statement.executeQuery("SELECT user_id, stage, attempt_count, media_attempt_count, transcription_failures FROM ingestion_jobs WHERE id = 1")) {
                    assertThat(row.next()).isTrue(); assertThat(row.getLong("user_id")).isEqualTo(1);
                    assertThat(row.getString("stage")).isEqualTo("TRANSCRIPTION_PENDING");
                    assertThat(row.getInt("attempt_count")).isEqualTo(2); assertThat(row.getInt("media_attempt_count")).isEqualTo(1);
                    assertThat(row.getInt("transcription_failures")).isZero();
                }
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement()) {
                    statement.execute("INSERT INTO fragment_knowledge (fragment_id, user_id, duration_ms, summary, keywords, completed_at) VALUES (1, 1, 2000, '原始导数摘要', JSON_ARRAY('导数'), UTC_TIMESTAMP(3))");
                }
                assertThat(Flyway.configure().dataSource(url, username, password).target("6").load().migrate().migrationsExecuted).isEqualTo(1);
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement();
                     var row = statement.executeQuery("SELECT k.summary, k.keywords, k.enriched_summary, k.categories, j.knowledge_attempt_count FROM fragment_knowledge k JOIN ingestion_jobs j ON j.fragment_id = k.fragment_id WHERE k.fragment_id = 1")) {
                    assertThat(row.next()).isTrue(); assertThat(row.getString("summary")).isEqualTo("原始导数摘要");
                    assertThat(row.getString("keywords")).contains("导数"); assertThat(row.getString("enriched_summary")).isNull();
                    assertThat(row.getString("categories")).isNull(); assertThat(row.getInt("knowledge_attempt_count")).isZero();
                }
                assertThat(Flyway.configure().dataSource(url, username, password).target("7").load().migrate().migrationsExecuted).isEqualTo(1);
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement();
                     var row = statement.executeQuery("SELECT j.stage, j.index_attempt_count, k.summary FROM ingestion_jobs j JOIN fragment_knowledge k ON k.fragment_id = j.fragment_id WHERE j.id = 1")) {
                    assertThat(row.next()).isTrue(); assertThat(row.getString("stage")).isEqualTo("TRANSCRIPTION_PENDING");
                    assertThat(row.getInt("index_attempt_count")).isZero(); assertThat(row.getString("summary")).isEqualTo("原始导数摘要");
                }
                assertThat(Flyway.configure().dataSource(url, username, password).target("8").load().migrate().migrationsExecuted).isEqualTo(1);
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement()) {
                    statement.execute("INSERT INTO chat_sessions (user_id, idempotency_key, title, created_at, updated_at) VALUES (1, '00000000-0000-0000-0000-000000000001', '升级后的数学对话', UTC_TIMESTAMP(3), UTC_TIMESTAMP(3))");
                    try (var row = statement.executeQuery("SELECT k.summary, c.title FROM fragment_knowledge k JOIN chat_sessions c ON c.user_id = k.user_id WHERE k.fragment_id = 1")) {
                        assertThat(row.next()).isTrue(); assertThat(row.getString("summary")).isEqualTo("原始导数摘要"); assertThat(row.getString("title")).isEqualTo("升级后的数学对话");
                    }
                }
                assertThat(Flyway.configure().dataSource(url, username, password).target("9").load().migrate().migrationsExecuted).isEqualTo(1);
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement();
                     var row = statement.executeQuery("SELECT title FROM chat_sessions WHERE user_id = 1")) { assertThat(row.next()).isTrue(); assertThat(row.getString("title")).isEqualTo("升级后的数学对话"); }
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement()) {
                    statement.execute("INSERT INTO chat_turns (session_id, user_id, idempotency_key, question, state, answer, lease_token, lease_expires_at, auth_version, created_at, completed_at, context_truncated, model_rounds, tool_calls) SELECT id, user_id, '00000000-0000-0000-0000-000000000002', '旧问题', 'COMPLETED', '旧答案', '00000000-0000-0000-0000-000000000003', UTC_TIMESTAMP(3) + INTERVAL 1 MINUTE, 0, UTC_TIMESTAMP(3), UTC_TIMESTAMP(3), FALSE, 1, 0 FROM chat_sessions WHERE user_id = 1");
                }
                assertThat(Flyway.configure().dataSource(url, username, password).target("10").load().migrate().migrationsExecuted).isEqualTo(1);
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement()) {
                    try (var row = statement.executeQuery("SELECT question, answer, state FROM chat_turns WHERE user_id = 1")) { assertThat(row.next()).isTrue(); assertThat(row.getString("question")).isEqualTo("旧问题"); assertThat(row.getString("answer")).isEqualTo("旧答案"); assertThat(row.getString("state")).isEqualTo("COMPLETED"); }
                    try (var row = statement.executeQuery("SELECT GROUP_CONCAT(column_name ORDER BY seq_in_index) AS columns_list FROM information_schema.statistics WHERE table_schema = DATABASE() AND table_name = 'chat_turns' AND index_name = 'idx_chat_turn_session_page'")) { assertThat(row.next()).isTrue(); assertThat(row.getString("columns_list")).isEqualTo("session_id,user_id,id"); }
                }
                assertThat(Flyway.configure().dataSource(url, username, password).target("11").load().migrate().migrationsExecuted).isEqualTo(1);
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement()) {
                    try (var row = statement.executeQuery("SELECT question, answer FROM chat_turns WHERE user_id = 1")) { assertThat(row.next()).isTrue(); assertThat(row.getString("question")).isEqualTo("旧问题"); assertThat(row.getString("answer")).isEqualTo("旧答案"); }
                    try (var row = statement.executeQuery("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name IN ('daily_digests','daily_digest_sources','daily_digest_checkpoints','daily_digest_requests')")) { assertThat(row.next()).isTrue(); assertThat(row.getInt(1)).isEqualTo(4); }
                }
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement()) {
                    statement.execute("UPDATE fragments SET created_at='2026-10-06 13:59:00' WHERE id=1");
                    statement.execute("INSERT INTO fragments (id,user_id,source_url,source_hash,source_host,business_date,business_zone,status,created_at) VALUES (2,1,'https://b23.tv/late',REPEAT('b',64),'b23.tv','2026-10-07','Asia/Shanghai','QUEUED','2026-10-07 15:00:00')");
                }
                assertThat(Flyway.configure().dataSource(url, username, password).target("12").load().migrate().migrationsExecuted).isEqualTo(1);
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement();
                     var rows = statement.executeQuery("SELECT business_date,due_at,version,scheduled_version FROM daily_digest_changes WHERE user_id=1 ORDER BY business_date")) {
                    assertThat(rows.next()).isTrue(); assertThat(rows.getString("due_at")).startsWith("2026-10-06 14:00:00");
                    assertThat(rows.getLong("version")).isEqualTo(1); assertThat(rows.getLong("scheduled_version")).isZero();
                    assertThat(rows.next()).isTrue(); assertThat(rows.getString("due_at")).startsWith("2026-10-07 16:15:00"); assertThat(rows.next()).isFalse();
                }
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement()) {
                    statement.execute("INSERT INTO fragment_transcriptions(fragment_id,user_id,task_key,task_id,submitted_at) VALUES (1,1,'upgrade-key','upgrade-task','2026-10-06 10:00:00')");
                }
                assertThat(Flyway.configure().dataSource(url, username, password).target("13").load().migrate().migrationsExecuted).isEqualTo(1);
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement();
                     var rows = statement.executeQuery("SELECT task_key,task_id,submitted_at,requery_at FROM fragment_transcriptions WHERE fragment_id=1")) {
                    assertThat(rows.next()).isTrue(); assertThat(rows.getString("task_id")).isEqualTo("upgrade-task"); assertThat(rows.getString("task_key")).isEqualTo("upgrade-key");
                    assertThat(rows.getString("submitted_at")).startsWith("2026-10-06 10:00:00"); assertThat(rows.getTimestamp("requery_at")).isNull();
                }
                assertThat(Flyway.configure().dataSource(url, username, password).target("14").load().migrate().migrationsExecuted).isEqualTo(1);
                try (var connection = java.sql.DriverManager.getConnection(url, username, password); var statement = connection.createStatement();
                     var row = statement.executeQuery("SELECT COUNT(*) FROM fragment_deletions")) {
                    assertThat(row.next()).isTrue(); assertThat(row.getLong(1)).isZero();
                }
                assertThat(Flyway.configure().dataSource(url, username, password).target("18").load().migrate().migrationsExecuted).isEqualTo(4);
                try (var connection = java.sql.DriverManager.getConnection(url, username, password);
                     var statement = connection.createStatement()) {
                    statement.execute("""
                        INSERT INTO knowledge_segments(user_id,fragment_id,start_ms,end_ms,note,created_at,updated_at)
                        VALUES (1,1,0,1200,'旧时间笔记',NOW(),NOW())
                        """);
                    statement.execute("""
                        INSERT INTO visual_jobs (user_id,fragment_id,source_sha256,status,due_at,created_at,updated_at)
                        VALUES (1,1,REPEAT('a',64),'READY',NOW(),NOW(),NOW())
                        """);
                    statement.execute("""
                        INSERT INTO fragment_visual_frames
                        (fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence)
                        VALUES (1,1,0,REPEAT('a',64),'test','frame',REPEAT('b',64),64,'OK','旧画面文字',JSON_OBJECT())
                        """);
                }
                var upgrade = Flyway.configure().dataSource(url, username, password).target("21").load();
                assertThat(upgrade.migrate().migrationsExecuted).isEqualTo(3);
                assertThat(upgrade.migrate().migrationsExecuted).isZero();
                try (var connection = java.sql.DriverManager.getConnection(url, username, password);
                     var statement = connection.createStatement();
                     var rows = statement.executeQuery("""
                         SELECT v.ocr_text,v.caption_status,v.caption_text,n.note,n.end_ms,t.answer
                         FROM fragment_visual_frames v JOIN knowledge_segments n USING (fragment_id,user_id)
                         JOIN chat_turns t ON t.user_id=v.user_id WHERE v.fragment_id=1 AND v.at_ms=0
                         """)) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getString("ocr_text")).isEqualTo("旧画面文字");
                    assertThat(rows.getString("caption_status")).isEqualTo("NOT_REQUESTED");
                    assertThat(rows.getString("caption_text")).isNull();
                    assertThat(rows.getString("note")).isEqualTo("旧时间笔记");
                    assertThat(rows.getLong("end_ms")).isEqualTo(1200);
                    assertThat(rows.getString("answer")).isEqualTo("旧答案");
                    assertThat(rows.next()).isFalse();
                }
                try (var connection = java.sql.DriverManager.getConnection(url, username, password);
                     var statement = connection.createStatement()) {
                    statement.execute("""
                        INSERT INTO chat_turn_sources(turn_id,user_id,fragment_id,ordinal,snapshot)
                        SELECT id,user_id,1,0,JSON_OBJECT('fragmentId',1,'match',JSON_OBJECT('chunkOrdinal',3,'text','旧证据'))
                        FROM chat_turns WHERE user_id=1
                        """);
                }
                assertThat(Flyway.configure().dataSource(url, username, password).target("22").load()
                        .migrate().migrationsExecuted).isEqualTo(1);
                try (var connection = java.sql.DriverManager.getConnection(url, username, password);
                     var statement = connection.createStatement();
                     var row = statement.executeQuery("""
                         SELECT chunk_ordinal,snapshot->>'$.match.text' AS excerpt
                         FROM chat_turn_sources WHERE user_id=1 AND fragment_id=1 AND ordinal=0
                         """)) {
                    assertThat(row.next()).isTrue();
                    assertThat(row.getInt("chunk_ordinal")).isEqualTo(3);
                    assertThat(row.getString("excerpt")).isEqualTo("旧证据");
                }
                try (var connection = java.sql.DriverManager.getConnection(url, username, password);
                     var statement = connection.createStatement()) {
                    statement.execute("UPDATE fragments SET note='想记住公式' WHERE id=1");
                }
                assertThat(Flyway.configure().dataSource(url, username, password).target("23").load()
                        .migrate().migrationsExecuted).isEqualTo(1);
                try (var connection = java.sql.DriverManager.getConnection(url, username, password);
                     var statement = connection.createStatement()) {
                    try (var row = statement.executeQuery("""
                            SELECT f.note,i.kind FROM fragments f LEFT JOIN collection_intents i
                            ON i.user_id=f.user_id AND i.fragment_id=f.id WHERE f.id=1
                            """)) {
                        assertThat(row.next()).isTrue();
                        assertThat(row.getString("note")).isEqualTo("想记住公式");
                        assertThat(row.getString("kind")).isNull();
                    }
                    String insert = "INSERT INTO collection_intents(user_id,fragment_id,kind,custom_label,updated_at) VALUES ";
                    for (String invalid : java.util.List.of("(2,1,'EXAM',NULL,NOW())", "(1,1,'CUSTOM','   ',NOW())",
                            "(1,1,'PROJECT','非法标签',NOW())", "(1,1,'UNKNOWN',NULL,NOW())")) {
                        assertThatThrownBy(() -> statement.execute(insert + invalid)).isInstanceOf(java.sql.SQLException.class);
                    }
                    statement.execute(insert + "(1,1,'CUSTOM','竞赛答辩',NOW())");
                    assertThatThrownBy(() -> statement.execute(insert + "(1,1,'EXAM',NULL,NOW())"))
                            .isInstanceOf(java.sql.SQLIntegrityConstraintViolationException.class);
                }
                var v24 = Flyway.configure().dataSource(url, username, password).target("24").load();
                assertThat(v24.migrate().migrationsExecuted).isEqualTo(1);
                assertThat(v24.migrate().migrationsExecuted).isZero();
                var v25 = Flyway.configure().dataSource(url, username, password).target("25").load();
                assertThat(v25.migrate().migrationsExecuted).isEqualTo(1);
                assertThat(v25.migrate().migrationsExecuted).isZero();
                var v26 = Flyway.configure().dataSource(url, username, password).target("26").load();
                assertThat(v26.migrate().migrationsExecuted).isOne();
                assertThat(v26.migrate().migrationsExecuted).isZero();
                var v27 = Flyway.configure().dataSource(url, username, password).target("27").load();
                assertThat(v27.migrate().migrationsExecuted).isOne();
                assertThat(v27.migrate().migrationsExecuted).isZero();
                var v28 = Flyway.configure().dataSource(url, username, password).target("28").load();
                assertThat(v28.migrate().migrationsExecuted).isOne();
                assertThat(v28.migrate().migrationsExecuted).isZero();
                var v29=Flyway.configure().dataSource(url,username,password).target("29").load();
                assertThat(v29.migrate().migrationsExecuted).isOne();
                assertThat(v29.migrate().migrationsExecuted).isZero();
                try(var connection=java.sql.DriverManager.getConnection(url,username,password);var statement=connection.createStatement();
                    var row=statement.executeQuery("SELECT index_backfill_id FROM ingestion_jobs WHERE fragment_id=1")) {
                    assertThat(row.next()).isTrue();assertThat(row.getObject(1)).isNull();
                }
                try(var connection=java.sql.DriverManager.getConnection(url,username,password);var statement=connection.createStatement()) {
                    statement.execute("INSERT INTO backfill_jobs(user_id,fragment_id,idempotency_key,active_fragment) VALUES(1,1,'00000000-0000-0000-0000-000000000030',1)");
                }
                var v30=Flyway.configure().dataSource(url,username,password).target("30").load();
                assertThat(v30.migrate().migrationsExecuted).isOne();assertThat(v30.migrate().migrationsExecuted).isZero();
                try(var connection=java.sql.DriverManager.getConnection(url,username,password);var statement=connection.createStatement()) {
                    try(var row=statement.executeQuery("SELECT origin,state,revision FROM backfill_jobs WHERE fragment_id=1")) {
                        assertThat(row.next()).isTrue();assertThat(row.getString("origin")).isEqualTo("MANUAL");
                        assertThat(row.getString("state")).isEqualTo("PENDING");assertThat(row.getLong("revision")).isZero();
                    }
                    try(var row=statement.executeQuery("SELECT COUNT(*) FROM visual_index_refresh")) {assertThat(row.next()).isTrue();assertThat(row.getInt(1)).isZero();}
                }
                var v31=Flyway.configure().dataSource(url,username,password).target("31").load();
                assertThat(v31.migrate().migrationsExecuted).isOne();assertThat(v31.migrate().migrationsExecuted).isZero();
                var v32=Flyway.configure().dataSource(url,username,password).target("32").load();
                assertThat(v32.migrate().migrationsExecuted).isOne();assertThat(v32.migrate().migrationsExecuted).isZero();
                try(var connection=java.sql.DriverManager.getConnection(url,username,password);var statement=connection.createStatement()) {
                    statement.execute("INSERT INTO model_budgets(user_id,enabled,daily_call_limit,daily_cost_limit,currency,pricing_fingerprint,created_at,updated_at) VALUES(1,TRUE,10,1,'CNY',REPEAT('a',64),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    statement.execute("INSERT INTO model_usage(user_id,request_key,purpose,model,business_date,input_bytes,input_cap,output_cap,input_rate,output_rate,currency,reserved_cost,created_at) VALUES(1,UUID(),'ENRICHMENT','prior-model','2026-10-06',100,1000,100,1,2,'CNY',0.0012,UTC_TIMESTAMP(3))");
                }
                var v33=Flyway.configure().dataSource(url,username,password).target("33").load();
                assertThat(v33.migrate().migrationsExecuted).isOne();assertThat(v33.migrate().migrationsExecuted).isZero();
                var v34=Flyway.configure().dataSource(url,username,password).target("34").load();
                assertThat(v34.migrate().migrationsExecuted).isOne();assertThat(v34.migrate().migrationsExecuted).isZero();
                var v35=Flyway.configure().dataSource(url,username,password).target("35").load();
                assertThat(v35.migrate().migrationsExecuted).isOne();assertThat(v35.migrate().migrationsExecuted).isZero();
                var v36=Flyway.configure().dataSource(url,username,password).target("36").load();
                assertThat(v36.migrate().migrationsExecuted).isOne();assertThat(v36.migrate().migrationsExecuted).isZero();
                var v37=Flyway.configure().dataSource(url,username,password).target("37").load();
                assertThat(v37.migrate().migrationsExecuted).isOne();assertThat(v37.migrate().migrationsExecuted).isZero();
                var v38=Flyway.configure().dataSource(url,username,password).target("38").load();
                assertThat(v38.migrate().migrationsExecuted).isOne();assertThat(v38.migrate().migrationsExecuted).isZero();
                var v39=Flyway.configure().dataSource(url,username,password).target("39").load();
                assertThat(v39.migrate().migrationsExecuted).isOne();assertThat(v39.migrate().migrationsExecuted).isZero();
                var v40=Flyway.configure().dataSource(url,username,password).target("40").load();
                assertThat(v40.migrate().migrationsExecuted).isOne();assertThat(v40.migrate().migrationsExecuted).isZero();
                var v41=Flyway.configure().dataSource(url,username,password).target("41").load();
                assertThat(v41.migrate().migrationsExecuted).isOne();assertThat(v41.migrate().migrationsExecuted).isZero();
                var v42=Flyway.configure().dataSource(url,username,password).target("42").load();
                assertThat(v42.migrate().migrationsExecuted).isOne();assertThat(v42.migrate().migrationsExecuted).isZero();
                var v43=Flyway.configure().dataSource(url,username,password).target("43").load();
                assertThat(v43.migrate().migrationsExecuted).isOne();assertThat(v43.migrate().migrationsExecuted).isZero();
                var v44=Flyway.configure().dataSource(url,username,password).target("44").load();
                assertThat(v44.migrate().migrationsExecuted).isOne();assertThat(v44.migrate().migrationsExecuted).isZero();
                try(var c=java.sql.DriverManager.getConnection(url,username,password);var s=c.createStatement()) {
                    s.execute("INSERT INTO feynman_generation_jobs(user_id,segment_id,fragment_id,request_key,input_hash,pricing_hash,input_json,algorithm_version,due_at,created_at,updated_at) SELECT 1,id,1,UUID(),REPEAT('a',64),REPEAT('b',64),JSON_OBJECT('learnerText','升级前复述'), 'EVIDENCE_FEYNMAN_V1',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3) FROM knowledge_segments WHERE user_id=1 AND fragment_id=1 LIMIT 1");
                }
                var v45=Flyway.configure().dataSource(url,username,password).target("45").load();
                assertThat(v45.migrate().migrationsExecuted).isOne();assertThat(v45.migrate().migrationsExecuted).isZero();
                try(var connection=java.sql.DriverManager.getConnection(url,username,password);var statement=connection.createStatement()) {
                    try(var row=statement.executeQuery("SELECT note,source_origin,start_ms,end_ms FROM knowledge_segments WHERE user_id=1 AND fragment_id=1")){
                        assertThat(row.next()).isTrue();assertThat(row.getString("note")).isEqualTo("旧时间笔记");
                        assertThat(row.getString("source_origin")).isEqualTo("USER");assertThat(row.getLong("start_ms")).isZero();assertThat(row.getLong("end_ms")).isEqualTo(1200);
                    }
                    try(var row=statement.executeQuery("SELECT claim_extraction_json,claim_extracted_at FROM fragment_knowledge WHERE fragment_id=1")){
                        assertThat(row.next()).isTrue();assertThat(row.getObject(1)).isNull();assertThat(row.getObject(2)).isNull();
                    }
                    try(var row=statement.executeQuery("SELECT claim_comparison_json,claim_compared_at FROM fragment_knowledge WHERE fragment_id=1")){
                        assertThat(row.next()).isTrue();assertThat(row.getObject(1)).isNull();assertThat(row.getObject(2)).isNull();
                    }
                    for(String table:java.util.List.of("knowledge_claims","claim_segment_exclusions","claim_relations","claim_comparison_jobs","review_cards","review_card_evidence","review_states","review_events","review_generation_jobs","review_card_content"))try(var row=statement.executeQuery("SELECT COUNT(*) FROM "+table)){
                        assertThat(row.next()).isTrue();assertThat(row.getInt(1)).isZero();
                    }
                    try(var row=statement.executeQuery("SELECT digest_id,state,purpose,model,reserved_cost,input_tokens FROM model_usage WHERE user_id=1")){
                        assertThat(row.next()).isTrue();assertThat(row.getObject(1)).isNull();assertThat(row.getString(2)).isEqualTo("STARTED");
                        assertThat(row.getString(3)).isEqualTo("ENRICHMENT");assertThat(row.getString(4)).isEqualTo("prior-model");
                        assertThat(row.getBigDecimal(5)).isEqualByComparingTo("0.0012");assertThat(row.getObject(6)).isNull();
                    }
                    try(var row=statement.executeQuery("SELECT enabled,daily_call_limit,pricing_fingerprint FROM model_budgets WHERE user_id=1")){
                        assertThat(row.next()).isTrue();assertThat(row.getBoolean(1)).isTrue();assertThat(row.getInt(2)).isEqualTo(10);assertThat(row.getString(3)).isEqualTo("a".repeat(64));
                    }
                    try(var row=statement.executeQuery("SELECT JSON_UNQUOTE(JSON_EXTRACT(input_json,'$.learnerText')),state,call_state,revision,usage_id,model FROM feynman_generation_jobs")){
                        assertThat(row.next()).isTrue();assertThat(row.getString(1)).isEqualTo("升级前复述");assertThat(row.getString(2)).isEqualTo("PENDING");assertThat(row.getString(3)).isEqualTo("NOT_STARTED");assertThat(row.getLong(4)).isOne();assertThat(row.getObject(5)).isNull();assertThat(row.getObject(6)).isNull();assertThat(row.next()).isFalse();
                    }
                    try(var row=statement.executeQuery("SELECT COUNT(*) FROM model_usage")){assertThat(row.next()).isTrue();assertThat(row.getInt(1)).isOne();}
                    try(var row=statement.executeQuery("SELECT COUNT(*) FROM model_budgets")){assertThat(row.next()).isTrue();assertThat(row.getInt(1)).isOne();}
                }
                try(var connection=java.sql.DriverManager.getConnection(url,username,password);var statement=connection.createStatement()) {
                    try(var row=statement.executeQuery("SELECT COUNT(*) FROM index_backfill_batches")) {assertThat(row.next()).isTrue();assertThat(row.getInt(1)).isZero();}
                    try(var row=statement.executeQuery("SELECT COUNT(*) FROM index_backfill_items")) {assertThat(row.next()).isTrue();assertThat(row.getInt(1)).isZero();}
                    try(var row=statement.executeQuery("SELECT origin,state,revision FROM backfill_jobs WHERE fragment_id=1")) {
                        assertThat(row.next()).isTrue();assertThat(row.getString("origin")).isEqualTo("MANUAL");
                        assertThat(row.getString("state")).isEqualTo("PENDING");assertThat(row.getLong("revision")).isZero();
                    }
                }
                try (var connection = java.sql.DriverManager.getConnection(url, username, password);
                     var statement = connection.createStatement();
                     var row = statement.executeQuery("SELECT concept_candidates FROM fragment_knowledge WHERE fragment_id=1")) {
                    assertThat(row.next()).isTrue();
                    assertThat(row.getString(1)).isNull();
                }
                try (var connection = java.sql.DriverManager.getConnection(url, username, password);
                     var statement = connection.createStatement()) {
                    try (var row = statement.executeQuery("""
                            SELECT f.note,i.custom_label,(SELECT COUNT(*) FROM fragment_similarities) AS pairs
                            FROM fragments f JOIN collection_intents i ON i.fragment_id=f.id WHERE f.id=1
                            """)) {
                        assertThat(row.next()).isTrue();
                        assertThat(row.getString("note")).isEqualTo("想记住公式");
                        assertThat(row.getString("custom_label")).isEqualTo("竞赛答辩");
                        assertThat(row.getInt("pairs")).isZero();
                    }
                    try (var row = statement.executeQuery("SELECT COUNT(*) FROM similarity_discovery")) {
                        assertThat(row.next()).isTrue();
                        assertThat(row.getLong(1)).isZero();
                    }
                    statement.execute("DELETE FROM fragments WHERE id=1");
                    try (var row = statement.executeQuery("SELECT COUNT(*) FROM collection_intents")) {
                        assertThat(row.next()).isTrue();
                        assertThat(row.getLong(1)).isZero();
                    }
                }
            } finally { ddl.execute("DROP DATABASE " + schema); }
        }
    }

    @Test void upgradesV54WithoutCreatingOfflineJobsOrLosingExistingData() throws Exception {
        String schema="fragpicker_offline_upgrade_"+java.util.UUID.randomUUID().toString().replace("-", "");
        String original=System.getenv("DB_TEST_URL");int q=original.indexOf('?');
        String address=q<0?original:original.substring(0,q);
        String url=address.substring(0,address.lastIndexOf('/')+1)+schema+(q<0?"":original.substring(q));
        String user=System.getenv("DB_TEST_USERNAME"),password=System.getenv("DB_TEST_PASSWORD");
        try(var admin=java.sql.DriverManager.getConnection(original,user,password);var ddl=admin.createStatement()){
            ddl.execute("CREATE DATABASE "+schema+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            try{
                Flyway.configure().dataSource(url,user,password).target("54").load().migrate();
                try(var db=java.sql.DriverManager.getConnection(url,user,password);var sql=db.createStatement()){
                    sql.execute("INSERT INTO users(id,username,username_normalized,password_hash) VALUES(1,'offline-old','offline-old','fixture-only')");
                    sql.execute("INSERT INTO fragments(id,user_id,source_url,source_hash,source_host,business_date,business_zone,status,note,created_at) VALUES(1,1,'https://b23.tv/offline-old',REPEAT('a',64),'b23.tv','2026-10-06','Asia/Shanghai','READY','原始笔记',UTC_TIMESTAMP(3))");
                }
                var upgraded=Flyway.configure().dataSource(url,user,password).target("58").load();
                assertThat(upgraded.migrate().migrationsExecuted).isEqualTo(4); // V55/V56 plus explicit frame upgrades V57/V58.
                upgraded.validate();
                assertThat(upgraded.info().current().getVersion().toString()).isEqualTo("58");
                assertThat(upgraded.migrate().migrationsExecuted).isZero();
                try(var db=java.sql.DriverManager.getConnection(url,user,password);var sql=db.createStatement()){
                    try(var rows=sql.executeQuery("SELECT note,status,user_id FROM fragments WHERE id=1")){assertThat(rows.next()).isTrue();assertThat(rows.getString(1)).isEqualTo("原始笔记");assertThat(rows.getString(2)).isEqualTo("READY");assertThat(rows.getLong(3)).isEqualTo(1);}
                    try(var row=sql.executeQuery("SELECT instance_id FROM server_instance WHERE id=1")){assertThat(row.next()).isTrue();assertThat(java.util.UUID.fromString(row.getString(1)).toString()).isEqualTo(row.getString(1));assertThat(row.next()).isFalse();}
                    for(String table:java.util.List.of("offline_packages","offline_package_assets","sync_changes","offline_sync_heads","visual_embedding_backfills"))try(var rows=sql.executeQuery("SELECT COUNT(*) FROM "+table)){assertThat(rows.next()).isTrue();assertThat(rows.getLong(1)).isZero();}
                    sql.execute("UPDATE fragments SET note='升级后笔记' WHERE id=1");
                    try(var rows=sql.executeQuery("SELECT COUNT(*) FROM offline_packages")){assertThat(rows.next()).isTrue();assertThat(rows.getLong(1)).isZero();}
                }
            }finally{ddl.execute("DROP DATABASE "+schema);}
        }
    }

    @Test void resourceKeysAndSimilarityPairsEnforceOwnershipOrderingAndCleanup() {
        var owner = account("PairOwner", "pairowner");
        var other = account("PairOther", "pairother");
        users.insert(owner);
        users.insert(other);
        long user = owner.getId();
        long[] ids = new long[5];
        for (int i = 1; i <= 4; i++) {
            jdbc.update("""
                    INSERT INTO fragments(user_id,source_url,source_hash,source_host,business_date,business_zone,created_at)
                    VALUES (?,?,SHA2(?,256),'b23.tv',CURRENT_DATE,'Asia/Shanghai',NOW())
                    """, i == 4 ? other.getId() : user, "https://b23.tv/" + i, "sample" + i);
            ids[i] = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        }
        String key = "INSERT INTO fragment_platform_keys VALUES (?,?,'BILIBILI','BV1GJ411x7h7:1')";
        jdbc.update(key, user, ids[1]);
        jdbc.update(key, user, ids[2]);
        assertThatThrownBy(() -> jdbc.update(key, user, ids[4])).isInstanceOf(org.springframework.dao.DataAccessException.class);
        String insert = """
                INSERT INTO fragment_similarities(user_id,lower_id,higher_id,algorithm_version,input_digest,
                    same_file,transcript_score,evidence,analyzed_at)
                VALUES (?,?,?,'v1',UNHEX(SHA2('inputs',256)),?,?,?,NOW())
                """;
        for (int[] pair : java.util.List.of(new int[]{1,1}, new int[]{2,1}, new int[]{1,4})) {
            assertThatThrownBy(() -> jdbc.update(insert, user, ids[pair[0]], ids[pair[1]], true, null, "{}"))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
        }
        assertThatThrownBy(() -> jdbc.update(insert, other.getId(), ids[1], ids[4], true, null, "{}"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        for (Object score : new Object[]{null, -0.1, 1.1}) {
            assertThatThrownBy(() -> jdbc.update(insert, user, ids[1], ids[2], false, score, "{}"))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
        }
        assertThatThrownBy(() -> jdbc.update(insert, user, ids[1], ids[2], true, null, "[]"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        jdbc.update(insert, user, ids[1], ids[2], true, null, "{}");
        jdbc.update(insert, user, ids[2], ids[3], false, 0.86, "{}");
        assertThatThrownBy(() -> jdbc.update(insert, user, ids[1], ids[2], true, null, "{}"))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        String job = """
                INSERT INTO similarity_discovery(user_id,fragment_id,algorithm_version,status,upper_id,
                    initial_count,due_at,started_at,updated_at)
                VALUES(?,?,'v1','PENDING',?,2,NOW(),NOW(),NOW())
                """;
        String hit = "INSERT INTO similarity_discovery_hits(user_id,fragment_id,reference_id) VALUES(?,?,?)";
        assertThatThrownBy(() -> jdbc.update(job, user, ids[4], ids[3]))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        jdbc.update(job, user, ids[1], ids[3]);
        jdbc.update(job, user, ids[2], ids[3]);
        assertThatThrownBy(() -> jdbc.update(job, user, ids[2], ids[3])).isInstanceOf(DuplicateKeyException.class);
        for (long ref : new long[]{ids[1], ids[4]}) {
            assertThatThrownBy(() -> jdbc.update(hit, user, ids[1], ref))
                    .isInstanceOf(org.springframework.dao.DataAccessException.class);
        }
        assertThatThrownBy(() -> jdbc.update("UPDATE similarity_discovery SET cursor_id=upper_id+1 WHERE user_id=?", user))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        jdbc.update(hit, user, ids[1], ids[2]);
        jdbc.update(hit, user, ids[2], ids[3]);
        jdbc.update("DELETE FROM fragments WHERE user_id=? AND id=?", user, ids[2]);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM similarity_discovery WHERE user_id=?", Integer.class, user)).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM similarity_discovery_hits WHERE user_id=?", Integer.class, user)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragment_similarities WHERE user_id=?", Integer.class, user)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragment_platform_keys WHERE user_id=?", Integer.class, user)).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragments WHERE user_id=?", Integer.class, user)).isEqualTo(2);
    }

    @Test void graphRequiresOwnedChunkEvidenceForBothEndpointsAndCleansOnlyDeletedEvidence() {
        var owner = account("GraphOwner", "graphowner");
        var other = account("GraphOther", "graphother");
        users.insert(owner);
        users.insert(other);
        long user = owner.getId(), foreign = other.getId();
        var integrity = org.springframework.dao.DataIntegrityViolationException.class;
        String node = "INSERT INTO knowledge_concepts(user_id,display_name) VALUES(?,?)";
        String alias = "INSERT INTO concept_aliases(user_id,name_key,concept_id) VALUES(?,?,?)";
        long[] ids = new long[3];
        for (int i = 0; i < 3; i++) {
            long account = i == 2 ? foreign : user;
            String name = i == 1 ? "变化率" : "导数";
            jdbc.update(node, account, name);
            ids[i] = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
            jdbc.update(alias, account, name, ids[i]);
        }
        jdbc.update(alias, user, "derivative", ids[0]);
        assertThatThrownBy(() -> jdbc.update(alias, user, "derivative", ids[1])).isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.update(alias, user, "外部", ids[2])).isInstanceOf(integrity);
        jdbc.update("""
            INSERT INTO fragments(user_id,source_url,source_hash,source_host,business_date,business_zone,created_at)
            VALUES (?,'https://example.org/math',REPEAT('b',64),'example.org',CURDATE(),'Asia/Shanghai',NOW())
            """, user);
        long video = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("""
            INSERT INTO fragment_indexes(fragment_id,user_id,model_id,chunker_version,dimensions,chunk_count,indexed_at)
            VALUES (?,?,'test','v1',512,2,NOW())
            """, video, user);
        String link = "INSERT INTO segment_concepts(user_id,fragment_id,chunk_ordinal,concept_id,origin) VALUES(?,?,?,?,'KEYWORD')";
        String edge = """
            INSERT INTO concept_relations(user_id,fragment_id,chunk_ordinal,source_id,target_id,relation_kind,origin)
            VALUES (?,?,?,?,?,?,'LOCAL')
            """;
        for (int n = 0; n < 2; n++) {
            jdbc.update("""
                INSERT INTO fragment_index_chunks(fragment_id,user_id,ordinal,source_kind,start_ms,end_ms,content,embedding)
                VALUES (?,?,?,'TRANSCRIPT',0,1000,'导数表示变化率',REPEAT('x',2048))
                """, video, user, n);
            jdbc.update(link, user, video, n, ids[0]);
            int ordinal = n;
            assertThatThrownBy(() -> jdbc.update(edge, user, video, ordinal, ids[0], ids[1], "RELATED_TO"))
                    .isInstanceOf(integrity);
            jdbc.update(link, user, video, n, ids[1]);
            jdbc.update(edge, user, video, n, ids[0], ids[1], "RELATED_TO");
        }
        assertThatThrownBy(() -> jdbc.update(link, user, video, 2, ids[0])).isInstanceOf(integrity);
        assertThatThrownBy(() -> jdbc.update(link, user, video, 0, ids[2])).isInstanceOf(integrity);
        assertThatThrownBy(() -> jdbc.update(link, foreign, video, 0, ids[2])).isInstanceOf(integrity);
        assertThatThrownBy(() -> jdbc.update(edge, user, video, 0, ids[0], ids[1], "RELATED_TO"))
                .isInstanceOf(DuplicateKeyException.class);
        assertThatThrownBy(() -> jdbc.update(edge, user, video, 0, ids[1], ids[0], "RELATED_TO"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(edge, user, video, 0, ids[1], ids[1], "PART_OF"))
                .isInstanceOf(org.springframework.dao.DataAccessException.class);
        jdbc.update(edge, user, video, 0, ids[1], ids[0], "PREREQUISITE");
        jdbc.update("DELETE FROM fragment_index_chunks WHERE fragment_id=? AND ordinal=0", video);
        String count = "SELECT COUNT(*) FROM concept_relations WHERE user_id=?";
        assertThat(jdbc.queryForObject(count, Integer.class, user)).isOne();
        jdbc.update("DELETE FROM fragments WHERE id=?", video);
        assertThat(jdbc.queryForObject(count, Integer.class, user)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM segment_concepts WHERE user_id=?", Integer.class, user)).isZero();
        jdbc.update("DELETE FROM users WHERE id=?", user);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM concept_aliases WHERE user_id=?", Integer.class, user)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM concept_aliases WHERE user_id=?", Integer.class, foreign)).isOne();
    }

    @Test void relationPreferencesEnforceOwnedEndpointsCanonicalKeysAndIndependentLifecycle() {
        var owner=account("RelationOwner","relationowner");
        var other=account("RelationOther","relationother");
        users.insert(owner);users.insert(other);
        long user=owner.getId(),foreign=other.getId();
        long[] ids=new long[3];
        for(int i=0;i<3;i++) {
            jdbc.update("INSERT INTO knowledge_concepts(user_id,display_name) VALUES(?,?)",
                    i==2?foreign:user,"概念"+i);
            ids[i]=jdbc.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        }
        String insert="""
            INSERT INTO concept_relation_preferences(user_id,source_id,target_id,original_kind,hidden,corrected_kind,reversed,revision)
            VALUES(?,?,?,?,?,?,?,?)
            """;
        jdbc.update(insert,user,ids[0],ids[1],"RELATED_TO",true,"PREREQUISITE",true,1);
        var invalid=org.springframework.dao.DataAccessException.class;
        assertThatThrownBy(()->jdbc.update(insert,user,ids[0],ids[2],"PART_OF",false,null,false,1)).isInstanceOf(invalid);
        assertThatThrownBy(()->jdbc.update(insert,user,ids[1],ids[0],"RELATED_TO",false,null,false,1)).isInstanceOf(invalid);
        assertThatThrownBy(()->jdbc.update(insert,user,ids[0],ids[0],"PART_OF",false,null,false,1)).isInstanceOf(invalid);
        assertThatThrownBy(()->jdbc.update(insert,user,ids[0],ids[1],"BAD",false,null,false,1)).isInstanceOf(invalid);
        assertThatThrownBy(()->jdbc.update(insert,user,ids[0],ids[1],"PART_OF",false,"BAD",false,1)).isInstanceOf(invalid);
        assertThatThrownBy(()->jdbc.update(insert,user,ids[0],ids[1],"PART_OF",false,null,true,1)).isInstanceOf(invalid);
        assertThatThrownBy(()->jdbc.update(insert,user,ids[0],ids[1],"PART_OF",false,null,false,0)).isInstanceOf(invalid);
        assertThatThrownBy(()->jdbc.update(insert,user,ids[0],ids[1],"RELATED_TO",false,null,false,1)).isInstanceOf(DuplicateKeyException.class);
        String count="SELECT COUNT(*) FROM concept_relation_preferences WHERE user_id=?";
        // No index manifest FK: rebuilding a video's index must not erase a user choice.
        assertThat(jdbc.queryForObject(count,Integer.class,user)).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.key_column_usage WHERE table_schema=DATABASE() AND table_name='concept_relation_preferences' AND referenced_table_name IN ('fragment_indexes','fragment_index_chunks')",Integer.class)).isZero();
        jdbc.update("DELETE FROM knowledge_concepts WHERE user_id=? AND id=?",user,ids[0]);
        assertThat(jdbc.queryForObject(count,Integer.class,user)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_concepts WHERE user_id=?",Integer.class,foreign)).isOne();
    }

    private UserAccount account(String displayName, String normalized) {
        var user = new UserAccount();
        user.setUsername(displayName);
        user.setUsernameNormalized(normalized);
        user.setPasswordHash("test-only-placeholder-not-an-actual-password-hash");
        return user;
    }
}

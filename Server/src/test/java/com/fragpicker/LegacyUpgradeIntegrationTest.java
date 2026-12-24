package com.fragpicker;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.digest.*;
import com.fragpicker.knowledge.EnrichmentResult.Category;
import com.fragpicker.knowledge.index.VectorCodec;
import java.net.URI;
import java.sql.*;
import java.time.LocalDate;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;

/** Real MySQL upgrades on newly created UUID schemas, never a production import or Flyway clean. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties={
    "fragpicker.integrations.chat.enabled=false", "fragpicker.integrations.parsevideo.enabled=false",
    "fragpicker.integrations.oss.enabled=false", "fragpicker.integrations.tingwu.enabled=false",
    "fragpicker.integrations.visual.enabled=false", "fragpicker.knowledge.search.rerank.enabled=false",
    "fragpicker.ingestion.worker.enabled=false", "fragpicker.ingestion.media-worker.enabled=false",
    "fragpicker.ingestion.transcription-worker.enabled=false", "fragpicker.ingestion.cleanup-worker.enabled=false",
    "fragpicker.ingestion.visual-worker.enabled=false", "fragpicker.ingestion.visual-embedding-worker.enabled=false",
    "fragpicker.knowledge.index.enabled=false", "fragpicker.knowledge.index.refresh-visual-enabled=false",
    "fragpicker.knowledge.enrichment.enabled=false", "fragpicker.knowledge.discovery.enabled=false",
    "fragpicker.digest.worker.enabled=false", "fragpicker.digest.schedule.enabled=false",
    "fragpicker.reports.enabled=false", "fragpicker.exports.enabled=false", "fragpicker.offline-packages.enabled=false",
    "fragpicker.review.generation.enabled=false", "fragpicker.feynman.generation.enabled=false",
    "fragpicker.actions.ai.enabled=false", "fragpicker.knowledge.claims.manual.enabled=false"
})
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class LegacyUpgradeIntegrationTest {
    private static final ObjectMapper JSON=new ObjectMapper().findAndRegisterModules();
    private static final String DATE="2026-10-06", PASSWORD="Legacy-migration-fixture-123";
    private static Fixture legacy;
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired Flyway flyway;

    @DynamicPropertySource static void database(DynamicPropertyRegistry r) throws Exception {
        if(legacy==null) {
            legacy=Fixture.create(16);
            seed(legacy.data());
            legacy.before=snapshot(legacy.data());
        }
        r.add("spring.datasource.url",()->legacy.url);
        r.add("spring.datasource.username",()->System.getenv("DB_TEST_USERNAME"));
        r.add("spring.datasource.password",()->System.getenv("DB_TEST_PASSWORD"));
    }

    @Test void v16DataSurvivesAllMigrationsAndActualLoginHistoryContentChatDigestReads() throws Exception {
        assertThat(flyway.info().current().getVersion().toString()).isEqualTo("58");
        flyway.validate();assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertPreserved(jdbc,legacy.before);
        assertThat(legacy.before.keySet()).contains("users","refresh_tokens","fragments","ingestion_jobs",
                "fragment_stored_media","fragment_transcriptions","fragment_knowledge","fragment_index_chunks",
                "chat_sessions","chat_turns","chat_turn_sources","daily_digests","daily_digest_sources","daily_digest_changes");
        assertThat(jdbc.queryForObject("SELECT chunk_ordinal FROM chat_turn_sources WHERE turn_id=401",Integer.class)).isNull();
        assertNoAutomaticJobs(jdbc);
        String instance=jdbc.queryForObject("SELECT instance_id FROM server_instance WHERE id=1",String.class);
        assertThat(UUID.fromString(instance).toString()).isEqualTo(instance);
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(jdbc.queryForObject("SELECT instance_id FROM server_instance WHERE id=1",String.class)).isEqualTo(instance);

        String owner=login("legacy_owner",11),other=login("legacy_other",12);
        var content=get(owner,"/api/v1/fragments/101/content");
        assertThat(content.path("status").asText()).isEqualTo("READY");
        assertThat(content.path("displayTitle").asText()).isEqualTo("历史标题🙂");
        assertThat(content.path("introduction").asText()).isEqualTo("历史简介");
        assertThat(content.path("note").asText()).isEqualTo("历史用户笔记🙂");
        assertThat(content.path("videoMediaPath").asText()).isEqualTo("/api/v1/fragments/101/media?kind=VIDEO");
        assertThat(get(owner,"/api/v1/fragments/101/transcript?limit=20").toString()).contains("历史逐字稿🙂");
        var history=get(owner,"/api/v1/fragments?date="+DATE).path("items");
        assertThat(history).hasSize(1);assertThat(history.get(0).path("fragmentId").asLong()).isEqualTo(101);
        var messages=get(owner,"/api/v1/chat/sessions/301/messages?limit=20").path("items");
        assertThat(messages).hasSize(1);assertThat(messages.get(0).path("answer").asText()).isEqualTo("历史回答。[资料101]");
        assertThat(messages.get(0).path("cards").get(0).path("match").path("chunkOrdinal").asInt()).isZero();
        assertThat(messages.get(0).path("cards").get(0).path("match").path("text").asText()).isEqualTo("历史逐字稿🙂");
        var digest=get(owner,"/api/v1/daily-digests/"+DATE);
        assertThat(digest.path("status").asText()).isEqualTo("READY");
        assertThat(digest.path("outdated").asBoolean()).isFalse();
        assertThat(digest.path("result").path("summary").asText()).isEqualTo("历史日总结🙂");
        assertThat(digest.path("result").path("sources").get(0).path("fragmentId").asLong()).isEqualTo(101);
        assertThat(get(other,"/api/v1/fragments?date="+DATE).path("items").get(0).path("fragmentId").asLong()).isEqualTo(102);
        for(String path:List.of("/api/v1/fragments/101/content","/api/v1/chat/sessions/301/messages?limit=20"))
            assertThat(http.exchange(path,HttpMethod.GET,auth(other),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage",Long.class)).isZero();
        System.out.println("LEGACY_V16_UPGRADE_OK rows=PRESERVED api=LOGIN_HISTORY_CONTENT_TRANSCRIPT_CHAT_DIGEST owners=ISOLATED paidJobs=0 repeat=NO_OP");
    }

    @Test void v57FrameJobProgressSurvivesV58WithoutImplicitBackfillOrConflatingControlRevision() throws Exception {
        Fixture frame=Fixture.create(56);JdbcTemplate data=frame.data();
        seed(data);
        assertThat(frame.flyway(57).migrate().migrationsExecuted).isOne();
        assertThat(data.queryForObject("SELECT COUNT(*) FROM visual_embedding_backfills",Long.class)).isZero();
        data.update("INSERT INTO visual_jobs(user_id,fragment_id,source_sha256,status,due_at,created_at,updated_at) VALUES(11,101,REPEAT('e',64),'READY','2026-10-06 01:00:00','2026-10-06 01:00:00','2026-10-06 01:00:00')");
        for(int i=1;i<=2;i++)data.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(101,11,?,REPEAT('c',64),'fixture',?,REPEAT(?,64),3,'OK','旧关键帧文字',JSON_OBJECT())",i*1000,"frame/"+i,i==1?"a":"b");
        float[] completedVector=new float[512];completedVector[0]=1;
        data.update("INSERT INTO visual_embeddings(fragment_id,user_id,at_ms,status,model_version,vector_bytes) VALUES(101,11,1000,'OK',?,?)",
                com.fragpicker.ingestion.framebackfill.FrameEmbeddingService.MODEL,VectorCodec.encode(completedVector));
        data.update("""
            INSERT INTO visual_embedding_backfills(user_id,fragment_id,request_key,model_version,state,revision,
                next_index,total_frames,snapshot_json,attempts,due_at,created_at,updated_at,active_fragment)
            VALUES(11,101,?,?,'PAUSED',19,1,2,JSON_ARRAY(JSON_OBJECT('atMs',1000,'sha256',REPEAT('a',64)),JSON_OBJECT('atMs',2000,'sha256',REPEAT('b',64))),
                2,'2026-10-06 01:00:00','2026-10-06 01:00:00','2026-10-06 01:00:00',101)
            """,UUID.randomUUID().toString(),com.fragpicker.ingestion.framebackfill.FrameEmbeddingService.MODEL);
        var before=snapshot(data);
        var latest=frame.flyway(58);assertThat(latest.migrate().migrationsExecuted).isOne();
        latest.validate();assertPreserved(data,before);
        assertThat(data.queryForObject("SELECT control_revision FROM visual_embedding_backfills",Long.class)).isOne();
        assertThatThrownBy(()->data.update("UPDATE visual_embedding_backfills SET control_revision=0"))
                .isInstanceOfSatisfying(org.springframework.dao.DataAccessException.class,error ->
                    assertThat(error.getMostSpecificCause()).isInstanceOfSatisfying(SQLException.class,sql -> {
                        assertThat(sql.getErrorCode()).isEqualTo(3819);
                        assertThat(sql.getMessage()).contains("ck_frame_control_revision");
                    }));
        assertThat(data.queryForObject("SELECT control_revision FROM visual_embedding_backfills",Long.class)).isOne();
        assertThat(data.update("UPDATE visual_embedding_backfills SET control_revision=2 WHERE user_id=11 AND control_revision=1")).isOne();
        assertThat(data.update("UPDATE visual_embedding_backfills SET control_revision=3 WHERE user_id=11 AND control_revision=1")).isZero();
        assertThat(data.queryForObject("SELECT revision FROM visual_embedding_backfills",Long.class)).isEqualTo(19);
        assertThat(data.queryForObject("SELECT next_index FROM visual_embedding_backfills",Integer.class)).isOne();
        assertThat(latest.migrate().migrationsExecuted).isZero();
        System.out.println("LEGACY_V57_CONTROL_UPGRADE_OK progress=UNCHANGED controlDefault=1 invalidZero=REJECTED staleCAS=REJECTED repeat=NO_OP");
    }

    private String login(String name,long id) {
        var response=http.postForEntity("/api/v1/auth/login",Map.of("username",name,"password",PASSWORD),JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().path("user").path("id").asLong()).isEqualTo(id);
        return response.getBody().path("accessToken").asText();
    }
    private HttpEntity<Void> auth(String token) {var h=new HttpHeaders();h.setBearerAuth(token);return new HttpEntity<>(h);}
    private JsonNode get(String token,String path) {
        var response=http.exchange(path,HttpMethod.GET,auth(token),JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);return response.getBody();
    }

    private static void assertNoAutomaticJobs(JdbcTemplate data) {
        for(String table:List.of("knowledge_segments","visual_jobs","backfill_jobs","index_backfill_batches",
                "visual_index_refresh","visual_embedding_backfills","model_usage","review_generation_jobs",
                "feynman_generation_jobs","action_ai_jobs","export_jobs","offline_packages"))
            assertThat(data.queryForObject("SELECT COUNT(*) FROM "+identifier(table),Long.class)).as(table).isZero();
    }
    private static String identifier(String value) {
        if(!value.matches("[a-z][a-z0-9_]*"))throw new IllegalArgumentException("Unexpected fixture identifier");
        return "`"+value+"`";
    }
    private record Table(List<String> columns,List<String> order,List<List<String>> rows) {}
    private static Map<String,Table> snapshot(JdbcTemplate data) {
        var result=new TreeMap<String,Table>();
        for(String table:data.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema=DATABASE() AND table_type='BASE TABLE' AND table_name<>'flyway_schema_history'",String.class)) {
            var columns=data.queryForList("SELECT column_name FROM information_schema.columns WHERE table_schema=DATABASE() AND table_name=? ORDER BY ordinal_position",String.class,table);
            var order=data.queryForList("SELECT column_name FROM information_schema.statistics WHERE table_schema=DATABASE() AND table_name=? AND index_name='PRIMARY' ORDER BY seq_in_index",String.class,table);
            result.put(table,new Table(columns,order,rows(data,table,columns,order)));
        }
        return result;
    }
    private static List<List<String>> rows(JdbcTemplate data,String table,List<String> columns,List<String> order) {
        String select=String.join(",",columns.stream().map(LegacyUpgradeIntegrationTest::identifier).toList());
        String sorted=order.isEmpty()?"":" ORDER BY "+String.join(",",order.stream().map(LegacyUpgradeIntegrationTest::identifier).toList());
        return data.query("SELECT "+select+" FROM "+identifier(table)+sorted,(rs,n)->{
            var row=new ArrayList<String>();
            for(int i=1;i<=columns.size();i++) {
                int type=rs.getMetaData().getColumnType(i);
                byte[] bytes=type==Types.VARBINARY || type==Types.BINARY || type==Types.LONGVARBINARY?rs.getBytes(i):null;
                row.add(bytes==null?rs.getString(i):HexFormat.of().formatHex(bytes));
            }
            return Collections.unmodifiableList(row);
        });
    }
    private static void assertPreserved(JdbcTemplate data,Map<String,Table> before) {
        before.forEach((table,old)->assertThat(rows(data,table,old.columns(),old.order())).as("preserved V16/V57 columns of %s",table).isEqualTo(old.rows()));
    }

    private static final class Fixture {
        final String url;Map<String,Table> before;
        private Fixture(String url) {this.url=url;}
        static Fixture create(int version) throws Exception {
            String original=System.getenv("DB_TEST_URL");URI address=URI.create(original.substring("jdbc:".length()));
            if(!"mysql".equals(address.getScheme()) || !"127.0.0.1".equals(address.getHost()) || address.getPort()<1024
                    || address.getPort()>65535 || !"/fragpicker_test".equals(address.getPath()) || address.getUserInfo()!=null)
                throw new IllegalArgumentException("Requires isolated loopback fragpicker_test fixture");
            String schema="fragpicker_legacy_"+UUID.randomUUID().toString().replace("-","");
            try(var connection=DriverManager.getConnection(original,System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var statement=connection.createStatement()) {
                statement.execute("CREATE DATABASE "+identifier(schema)+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            }
            String url="jdbc:mysql://127.0.0.1:"+address.getPort()+"/"+schema+(address.getRawQuery()==null?"":"?"+address.getRawQuery());
            var fixture=new Fixture(url);assertThat(fixture.flyway(version).migrate().migrationsExecuted).isEqualTo(version);
            return fixture; // Outer Test-MySql owner/port/process lifecycle removes its entire fresh instance after JVM exit.
        }
        JdbcTemplate data() {return new JdbcTemplate(new DriverManagerDataSource(url,System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD")));}
        Flyway flyway(int version) {return Flyway.configure().dataSource(url,System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD")).target(String.valueOf(version)).cleanDisabled(true).load();}
    }

    private static void seed(JdbcTemplate data) throws Exception {
        String hash=new BCryptPasswordEncoder().encode(PASSWORD);
        for(int i=0;i<2;i++) {
            long owner=11+i,video=101+i,session=301+i,turn=401+i,digest=501+i;
            String name=i==0?"legacy_owner":"legacy_other";
            data.update("INSERT INTO users(id,username,username_normalized,password_hash,token_version,created_at,updated_at) VALUES(?,?,?,?,3,'2026-10-06 01:00:00','2026-10-06 01:00:00')",owner,name,name,hash);
            data.update("INSERT INTO refresh_tokens(user_id,token_hash,family_id,expires_at,created_at) VALUES(?,REPEAT(?,64),?,'2030-01-01','2026-10-06 01:00:00')",owner,i==0?"a":"b",UUID.randomUUID().toString());
            data.update("INSERT INTO fragments(id,user_id,source_url,source_hash,source_host,note,business_date,business_zone,status,created_at,updated_at) VALUES(?,?,?,REPEAT('c',64),'example.invalid','历史用户笔记🙂',?,'Asia/Shanghai','READY','2026-10-06 01:00:00','2026-10-06 01:00:00')",video,owner,"https://example.invalid/legacy/"+video,DATE);
            data.update("INSERT INTO ingestion_jobs(fragment_id,user_id,stage,next_attempt_at,created_at,updated_at) VALUES(?,?,'READY','2026-10-06 01:00:00','2026-10-06 01:00:00','2026-10-06 01:00:00')",video,owner);
            data.update("INSERT INTO submission_requests(user_id,idempotency_key,request_hash,fragment_id,duplicate,created_at) VALUES(?,?,REPEAT('d',64),?,FALSE,'2026-10-06 01:00:00')",owner,UUID.randomUUID().toString(),video);
            data.update("INSERT INTO fragment_video_metadata(fragment_id,user_id,title,video_url,author_name,parsed_at) VALUES(?,?,'历史视频🙂','https://example.invalid/video','历史作者','2026-10-06 01:00:00')",video,owner);
            for(String kind:List.of("VIDEO","COVER"))data.update("INSERT INTO fragment_stored_media(fragment_id,user_id,kind,bucket,object_key,size_bytes,sha256,content_type,stored_at) VALUES(?,?,?,'fixture',?,10,REPEAT('e',64),?,'2026-10-06 01:00:00')",video,owner,kind,"legacy/"+owner+"/"+kind,"VIDEO".equals(kind)?"video/mp4":"image/jpeg");
            data.update("INSERT INTO fragment_transcriptions(fragment_id,user_id,task_key,task_id,submitted_at) VALUES(?,?,?,?, '2026-10-06 01:00:00')",video,owner,"legacy-key-"+video,"legacy-task-"+video);
            data.update("INSERT INTO fragment_knowledge(fragment_id,user_id,duration_ms,summary,keywords,completed_at,enriched_summary,bullet_points,categories,enrichment_model,enriched_at,display_title,introduction) VALUES(?,?,10000,'历史原始摘要',JSON_ARRAY('知识'),'2026-10-06 01:00:00','历史智能摘要',JSON_ARRAY('知识点'),JSON_ARRAY('LEARNING'),'legacy-model','2026-10-06 01:00:00','历史标题🙂','历史简介')",video,owner);
            data.update("INSERT INTO fragment_sentences(fragment_id,user_id,ordinal,paragraph_id,speaker_id,sentence_id,start_ms,end_ms,content) VALUES(?,?,0,'p','s',77,1000,2000,'历史逐字稿🙂')",video,owner);
            data.update("INSERT INTO fragment_key_points(fragment_id,user_id,ordinal,sentence_id,start_ms,end_ms,content) VALUES(?,?,0,77,1000,2000,'历史知识点')",video,owner);
            data.update("INSERT INTO fragment_indexes(fragment_id,user_id,model_id,chunker_version,dimensions,chunk_count,indexed_at) VALUES(?,?,'legacy-bge','legacy-window-v1',512,1,'2026-10-06 01:00:00')",video,owner);
            float[] unit=new float[512];unit[0]=1;
            data.update("INSERT INTO fragment_index_chunks(fragment_id,user_id,ordinal,source_kind,source_ordinal,start_ms,end_ms,content,embedding) VALUES(?,?,0,'TRANSCRIPT',0,1000,2000,'历史逐字稿🙂',?)",video,owner,VectorCodec.encode(unit));
            data.update("INSERT INTO chat_sessions(id,user_id,idempotency_key,title,created_at,updated_at) VALUES(?,?,?,'历史会话','2026-10-06 01:00:00','2026-10-06 01:00:00')",session,owner,UUID.randomUUID().toString());
            data.update("INSERT INTO chat_turns(id,session_id,user_id,idempotency_key,question,state,answer,lease_token,lease_expires_at,auth_version,created_at,completed_at,context_truncated,model_rounds,tool_calls) VALUES(?,?,?,?,'旧问题','COMPLETED',?,?,'2026-10-06 01:01:00',3,'2026-10-06 01:00:00','2026-10-06 01:00:30',FALSE,1,0)",turn,session,owner,UUID.randomUUID().toString(),"历史回答。[资料"+video+"]",UUID.randomUUID().toString());
            var card=JSON.createObjectNode().put("fragmentId",video).put("title","历史视频🙂").put("author","历史作者").put("businessDate",DATE).put("summary","历史摘要").put("videoMediaPath","/api/v1/fragments/"+video+"/media?kind=VIDEO").put("coverMediaPath","/api/v1/fragments/"+video+"/media?kind=COVER").put("score",.5).put("semanticScore",.5).put("literalMatch",true);
            card.putArray("categories").add("LEARNING");
            card.putObject("match").put("sourceKind","TRANSCRIPT").put("sourceOrdinal",0).put("startMs",1000).put("endMs",2000).put("text","历史逐字稿🙂"); // Deliberately no chunkOrdinal in a legacy snapshot.
            data.update("INSERT INTO chat_turn_sources(turn_id,user_id,fragment_id,ordinal,snapshot) VALUES(?,?,?,0,?)",turn,owner,video,card.toString());
            var piece=new DigestPiece(owner,LocalDate.parse(DATE),1,1,"历史日总结🙂",List.of(new DigestPoint("历史知识点",List.of(video))),List.of(Category.LEARNING),List.of("知识"));
            data.update("INSERT INTO daily_digests(id,user_id,business_date,status,requested_revision,completed_revision,result_json,source_count,model_calls,completed_source_hash,next_run_at,generated_at,created_at,updated_at) VALUES(?,?,?,'READY',1,1,?,1,1,REPEAT('f',64),'2026-10-06 14:00:00','2026-10-06 14:00:00','2026-10-06 01:00:00','2026-10-06 14:00:00')",digest,owner,DATE,JSON.writeValueAsString(piece));
            data.update("INSERT INTO daily_digest_sources(digest_id,user_id,revision,fragment_id,source_json) VALUES(?,?,1,?,?)",digest,owner,video,card.toString());
            data.update("INSERT INTO daily_digest_checkpoints(digest_id,user_id,revision,request_hash,piece_json,created_at) VALUES(?,?,1,REPEAT('a',64),?,'2026-10-06 14:00:00')",digest,owner,JSON.writeValueAsString(piece));
            data.update("INSERT INTO daily_digest_requests(user_id,idempotency_key,digest_id,revision,created_at) VALUES(?,?,?,1,'2026-10-06 14:00:00')",owner,UUID.randomUUID().toString(),digest);
            data.update("INSERT INTO daily_digest_changes(user_id,business_date,version,scheduled_version,due_at,changed_at) VALUES(?,?,1,1,'2026-10-06 14:00:00','2026-10-06 14:00:00')",owner,DATE);
        }
    }
}

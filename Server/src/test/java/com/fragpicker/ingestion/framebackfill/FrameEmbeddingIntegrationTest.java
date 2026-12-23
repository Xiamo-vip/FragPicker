package com.fragpicker.ingestion.framebackfill;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.ingestion.*;
import com.fragpicker.integration.oss.OssMediaStorage;
import com.fragpicker.integration.visual.*;
import com.fragpicker.user.*;
import java.net.URI;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
@Import(FrameEmbeddingIntegrationTest.Config.class)
class FrameEmbeddingIntegrationTest {
    static final String SCHEMA="fragpicker_frame_"+UUID.randomUUID().toString().replace("-","");
    @Autowired FrameEmbeddingService jobs;@Autowired FrameEmbeddingMapper data;@Autowired UserAccountMapper users;
    @Autowired SubmissionService submissions;@Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired TestRestTemplate http;
    List<Long> owners=new ArrayList<>();
    static VisualProperties props(){return new VisualProperties(true,URI.create("http://127.0.0.1:1"),"fixture-only",12,false,Duration.ofSeconds(30),true,0);}
    @TestConfiguration(proxyBeanMethods=false) static class Config {
        @Bean @Primary FrameEmbeddingService testFrames(FrameEmbeddingMapper m,UserAccountMapper u,ObjectMapper j){return new FrameEmbeddingService(m,u,j,props(),true);}
    }
    @DynamicPropertySource static void database(DynamicPropertyRegistry r)throws Exception {
        String url=System.getenv("DB_TEST_URL"),u=System.getenv("DB_TEST_USERNAME"),p=System.getenv("DB_TEST_PASSWORD");
        if(url==null || !url.startsWith("jdbc:mysql://127.0.0.1:"))throw new IllegalStateException("Isolated loopback MySQL required");
        try(var c=java.sql.DriverManager.getConnection(url,u,p);var s=c.createStatement()){s.execute("CREATE DATABASE "+SCHEMA+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");}
        int q=url.indexOf('?');String base=q<0?url:url.substring(0,q);
        r.add("spring.datasource.url",()->base.substring(0,base.lastIndexOf('/')+1)+SCHEMA+(q<0?"":url.substring(q)));
        r.add("spring.datasource.username",()->u);r.add("spring.datasource.password",()->p);
        for(String key:List.of("fragpicker.integrations.chat.enabled","fragpicker.integrations.parsevideo.enabled","fragpicker.integrations.oss.enabled","fragpicker.integrations.tingwu.enabled","fragpicker.integrations.visual.enabled","fragpicker.ingestion.worker.enabled","fragpicker.ingestion.media-worker.enabled","fragpicker.ingestion.transcription-worker.enabled","fragpicker.ingestion.visual-worker.enabled","fragpicker.ingestion.visual-embedding-worker.enabled","fragpicker.ingestion.cleanup-worker.enabled","fragpicker.knowledge.index.enabled","fragpicker.knowledge.enrichment.enabled","fragpicker.digest.worker.enabled","fragpicker.digest.schedule.enabled"))r.add(key,()->false);
    }
    @AfterEach void cleanup(){for(long owner:owners)jdbc.update("DELETE FROM users WHERE id=?",owner);}
    @AfterAll static void drop()throws Exception{try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE "+SCHEMA);}}
    String key(){return UUID.randomUUID().toString();}
    long owner(){var u=new UserAccount();String n="frame_"+key().substring(0,12);u.setUsername(n);u.setUsernameNormalized(n);u.setPasswordHash("fixture-only");users.insert(u);owners.add(u.getId());return u.getId();}
    long video(long owner){long id=submissions.submit(owner,key(),new SubmissionRequest("https://b23.tv/"+key(),"fixture")).fragmentId();
        jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",id);
        jdbc.update("INSERT INTO visual_jobs(fragment_id,user_id,source_sha256,status,due_at,created_at,updated_at) VALUES(?,?,?,'READY',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",id,owner,"a".repeat(64));
        for(int i=0;i<2;i++)jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status) VALUES(?,?,?,?,?,?,?,?, 'EMPTY')",id,owner,i*1000,"b".repeat(64),"fixture","users/"+owner+"/fragments/"+id+"/frame/"+"c".repeat(64),"c".repeat(64),4);
        return id;
    }
    VisualClient.Embedding vector(){float[] v=new float[512];v[0]=1;return new VisualClient.Embedding(VisualClient.Status.OK,FrameEmbeddingService.MODEL,v);}
    FrameEmbeddingService.View create(long owner,long video){return jobs.create(owner,key(),new FrameEmbeddingService.Create(video,true));}
    void error(Runnable call,String code){assertThatThrownBy(call::run).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo(code));}
    @Test void requiresExplicitConsentOwnerAndIdempotency()throws Exception {
        long a=owner(),b=owner(),v=video(a);String key=key();
        error(()->jobs.create(a,key,new FrameEmbeddingService.Create(v,false)),"FRAME_UPGRADE_CONFIRMATION_REQUIRED");
        error(()->create(b,v),"FRAGMENT_NOT_FOUND");
        var task=jobs.create(a,key,new FrameEmbeddingService.Create(v,true));
        assertThat(jobs.create(a,key,new FrameEmbeddingService.Create(v,true))).isEqualTo(task);
        error(()->create(a,v),"FRAME_UPGRADE_ACTIVE");error(()->jobs.get(b,task.id()),"FRAME_UPGRADE_NOT_FOUND");
        assertThat(json.writeValueAsString(jobs.page(a,0,20))).doesNotContain("snapshot","leaseToken","userId","requestKey");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visual_embeddings",Integer.class)).isZero();
    }
    @Test void checkpointsPauseResumeAndRejectsStaleLeases(){
        long a=owner(),v=video(a);var task=create(a,v);var old=jobs.claim();
        var paused=jobs.change(a,task.id(),"pause",new FrameEmbeddingService.Change(jobs.get(a,task.id()).revision()));
        assertThat(jobs.complete(old,vector())).isFalse();assertThat(jobs.claim()).isNull();
        jobs.change(a,task.id(),"resume",new FrameEmbeddingService.Change(paused.revision()));
        var fresh=jobs.claim();assertThat(jobs.complete(fresh,vector())).isTrue();assertThat(jobs.complete(fresh,vector())).isFalse();
        assertThat(jobs.get(a,task.id()).completedFrames()).isEqualTo(1);
        assertThat(jobs.complete(jobs.claim(),vector())).isTrue();assertThat(jobs.get(a,task.id()).state()).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visual_embeddings WHERE user_id=?",Integer.class,a)).isEqualTo(2);
    }
    @Test void expiredLeaseIsReclaimedAndRetriesAreBounded(){
        long a=owner(),v=video(a);var task=create(a,v);var old=jobs.claim();
        jdbc.update("UPDATE visual_embedding_backfills SET lease_expires_at=TIMESTAMPADD(SECOND,-1,UTC_TIMESTAMP(3)) WHERE id=?",task.id());
        var fresh=jobs.claim();assertThat(jobs.complete(old,vector())).isFalse();jobs.failure(fresh,"MODEL_BUSY",true);
        jdbc.update("UPDATE visual_embedding_backfills SET due_at=UTC_TIMESTAMP(3) WHERE id=?",task.id());
        fresh=jobs.claim();jobs.failure(fresh,"MODEL_BUSY",true);assertThat(jobs.get(a,task.id()).state()).isEqualTo("FAILED");
        var retry=jobs.change(a,task.id(),"retry",new FrameEmbeddingService.Change(jobs.get(a,task.id()).revision()));
        assertThat(retry.completedFrames()).isZero();assertThat(jobs.claim().attempts()).isEqualTo(1);
    }
    @Test void changedSourceAndDeletedVideoNeverPublish(){
        long a=owner(),v=video(a);var task=create(a,v);var lease=jobs.claim();
        jdbc.update("UPDATE fragment_visual_frames SET sha256=? WHERE fragment_id=? AND at_ms=0","d".repeat(64),v);
        assertThat(jobs.complete(lease,vector())).isFalse();assertThat(jobs.get(a,task.id()).errorCode()).isEqualTo("FRAME_UPGRADE_SOURCE_CHANGED");
        jdbc.update("DELETE FROM fragments WHERE id=?",v);
        assertThat(data.get(a,task.id())).isNull();assertThat(jobs.complete(lease,vector())).isFalse();
    }
    @Test void workerReadsVerifiedOwnedFrameAndSkipsAlreadyCompletedVectors(){
        long a=owner(),v=video(a);var task=create(a,v);var storage=mock(OssMediaStorage.class);var client=mock(VisualClient.class);
        when(storage.exportFrame(anyLong(),anyLong(),anyString(),anyString(),anyLong(),anyString())).thenReturn(new byte[]{-1,-40,-1,-39});when(client.embedImage(any())).thenReturn(vector());
        var worker=new FrameEmbeddingWorker(jobs,storage,client,props());assertThat(worker.runOnce()).isTrue();assertThat(worker.runOnce()).isTrue();
        assertThat(jobs.get(a,task.id()).state()).isEqualTo("SUCCEEDED");verify(client,times(2)).embedImage(any());
        reset(client,storage);create(a,v);worker.runOnce();worker.runOnce();verifyNoInteractions(client,storage);
    }
    @Test void duplicateConcurrentRequestsShareOneJob()throws Exception {
        long a=owner(),v=video(a);String key=key();
        try(var pool=java.util.concurrent.Executors.newFixedThreadPool(2)){
            var one=pool.submit(()->jobs.create(a,key,new FrameEmbeddingService.Create(v,true)));
            var two=pool.submit(()->jobs.create(a,key,new FrameEmbeddingService.Create(v,true)));
            assertThat(one.get(10,java.util.concurrent.TimeUnit.SECONDS).id()).isEqualTo(two.get(10,java.util.concurrent.TimeUnit.SECONDS).id());
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visual_embedding_backfills WHERE user_id=?",Integer.class,a)).isEqualTo(1);
    }
    @Test void cancelOrWrongModelCannotPublishAndFailedRetryCannotOverlap(){
        long a=owner(),v=video(a);var task=create(a,v);var lease=jobs.claim();
        float[] values=new float[512];values[0]=1;
        assertThatThrownBy(()->jobs.complete(lease,new VisualClient.Embedding(VisualClient.Status.OK,"wrong:model",values))).isInstanceOf(IllegalArgumentException.class);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visual_embeddings WHERE user_id=?",Integer.class,a)).isZero();
        jobs.failure(lease,"FIXTURE_FAILURE",false);create(a,v);
        error(()->jobs.change(a,task.id(),"retry",new FrameEmbeddingService.Change(jobs.get(a,task.id()).revision())),"FRAME_UPGRADE_ACTIVE");
        var second=jobs.claim();jobs.change(a,second.id(),"cancel",new FrameEmbeddingService.Change(jobs.get(a,second.id()).revision()));
        assertThat(jobs.complete(second,vector())).isFalse();
    }
    @Test void checkpointFailureRollsBackVectorWrite(){
        long a=owner(),v=video(a);var task=create(a,v);var lease=jobs.claim();
        jdbc.execute("CREATE TRIGGER fixture_frame_checkpoint BEFORE UPDATE ON visual_embedding_backfills FOR EACH ROW BEGIN IF NEW.next_index>OLD.next_index THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'; END IF; END");
        try{assertThatThrownBy(()->jobs.complete(lease,vector())).isInstanceOf(RuntimeException.class);}
        finally{jdbc.execute("DROP TRIGGER fixture_frame_checkpoint");}
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM visual_embeddings WHERE user_id=?",Integer.class,a)).isZero();
        assertThat(jobs.get(a,task.id()).completedFrames()).isZero();assertThat(jobs.get(a,task.id()).state()).isEqualTo("RUNNING");
    }
    @Test void progressDoesNotInvalidateConfirmedControlButOtherUserActionsDo(){
        long a=owner(),v=video(a);var original=create(a,v);var lease=jobs.claim();jobs.complete(lease,vector());
        var progressed=jobs.get(a,original.id());assertThat(progressed.revision()).isGreaterThan(original.revision());
        assertThat(progressed.controlRevision()).isEqualTo(original.controlRevision());
        // Legacy clients retain strict progress-revision behavior.
        error(()->jobs.change(a,original.id(),"pause",new FrameEmbeddingService.Change(original.revision())),"FRAME_UPGRADE_CHANGED");
        var paused=jobs.change(a,original.id(),"pause",new FrameEmbeddingService.Change(original.revision(),original.controlRevision()));
        assertThat(paused.state()).isEqualTo("PAUSED");assertThat(paused.completedFrames()).isEqualTo(1);
        assertThat(paused.controlRevision()).isEqualTo(original.controlRevision()+1);
        error(()->jobs.change(a,original.id(),"cancel",new FrameEmbeddingService.Change(paused.revision(),original.controlRevision())),"FRAME_UPGRADE_CHANGED");
        jobs.change(a,original.id(),"resume",new FrameEmbeddingService.Change(paused.revision(),paused.controlRevision()));
        assertThat(jobs.complete(jobs.claim(),vector())).isTrue();
        var done=jobs.get(a,original.id());
        error(()->jobs.change(a,original.id(),"pause",new FrameEmbeddingService.Change(done.revision(),done.controlRevision())),"FRAME_UPGRADE_CHANGED");
    }
    @Test void authenticatedApiKeepsScopeAndRequiresConfirmation(){
        var credentials=Map.of("username","framehttp_"+key().substring(0,8),"password","Frame-test-password-123");
        var user=http.postForEntity("/api/v1/auth/register",credentials,com.fasterxml.jackson.databind.JsonNode.class).getBody();long a=user.path("id").asLong();owners.add(a);long v=video(a);
        String token=http.postForEntity("/api/v1/auth/login",credentials,com.fasterxml.jackson.databind.JsonNode.class).getBody().path("accessToken").asText();
        var h=new HttpHeaders();h.setBearerAuth(token);h.set("Idempotency-Key",key());h.setContentType(MediaType.APPLICATION_JSON);
        var response=http.exchange("/api/v1/backfills/frame-embeddings",HttpMethod.POST,new HttpEntity<>(new FrameEmbeddingService.Create(v,true),h),com.fasterxml.jackson.databind.JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        long id=response.getBody().path("id").asLong();long control=response.getBody().path("controlRevision").asLong();
        assertThat(control).isEqualTo(1);jobs.complete(jobs.claim(),vector());
        var pause=http.exchange("/api/v1/backfills/frame-embeddings/"+id+"/pause",HttpMethod.POST,
            new HttpEntity<>(new FrameEmbeddingService.Change(response.getBody().path("revision").asLong(),control),h),com.fasterxml.jackson.databind.JsonNode.class);
        assertThat(pause.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(pause.getBody().path("state").asText()).isEqualTo("PAUSED");
        assertThat(pause.getBody().path("controlRevision").asLong()).isEqualTo(2);
        var legacy=http.exchange("/api/v1/backfills/frame-embeddings/"+id+"/resume",HttpMethod.POST,
            new HttpEntity<>(Map.of("expectedRevision",pause.getBody().path("revision").asLong()),h),com.fasterxml.jackson.databind.JsonNode.class);
        assertThat(legacy.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(legacy.getBody().path("controlRevision").asLong()).isEqualTo(3);
        assertThat(http.getForEntity("/api/v1/backfills/frame-embeddings",String.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}

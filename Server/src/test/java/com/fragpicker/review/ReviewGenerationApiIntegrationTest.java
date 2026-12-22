package com.fragpicker.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.KnowledgeResultMapper;
import com.fragpicker.knowledge.segment.*;
import com.fragpicker.user.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class ReviewGenerationApiIntegrationTest {
    private static final String SCHEMA="fragpicker_review_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="间隔重复需要根据回忆表现安排下一次复习。";
    @Autowired ReviewCardService cards;
    @Autowired com.fragpicker.usage.UsageLedgerService ledger;
    @Autowired ReviewUsageGateway gateway;
    @Autowired ReviewGenerationExecutor executor;
    @Autowired ReviewGenerationWorker worker;
    @Autowired org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor scheduling;
    @Autowired ReviewGenerationJobService api;
    @Autowired ReviewGenerationQueue queue;
    @Autowired ReviewGenerationMapper jobs;
    @Autowired ReviewDraftPreviewService previews;
    @Autowired SegmentService segments;
    @Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired UserAccountMapper users;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;
    final List<Long> owners=new ArrayList<>();
    @DynamicPropertySource static void database(DynamicPropertyRegistry r){
        String original=System.getenv("DB_TEST_URL"),u=System.getenv("DB_TEST_USERNAME"),p=System.getenv("DB_TEST_PASSWORD");
        try(var c=java.sql.DriverManager.getConnection(original,u,p);var s=c.createStatement()){s.execute("CREATE DATABASE "+SCHEMA+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");}catch(java.sql.SQLException e){throw new IllegalStateException(e);}
        int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);
        r.add("spring.datasource.url",()->address.substring(0,address.lastIndexOf('/')+1)+SCHEMA+(q<0?"":original.substring(q)));
        r.add("spring.datasource.username",()->u);r.add("spring.datasource.password",()->p);
        r.add("fragpicker.review.generation.enabled",()->true);r.add("fragpicker.review.generation.poll-delay",()->"1h");
        r.add("fragpicker.integrations.chat.enabled",()->true);
        r.add("fragpicker.integrations.chat.api-key",()->"fixture-only-not-a-secret");r.add("fragpicker.integrations.chat.model",()->"review-fixture");
        r.add("fragpicker.integrations.chat.base-url",()->"http://127.0.0.1:"+provider().getAddress().getPort()+"/v1");
        r.add("fragpicker.integrations.chat.timeout",()->"2s");r.add("fragpicker.integrations.chat.max-output-tokens",()->256);
        r.add("fragpicker.usage.pricing-model",()->"review-fixture");r.add("fragpicker.usage.input-per-million",()->"1");r.add("fragpicker.usage.output-per-million",()->"2");r.add("fragpicker.usage.input-token-ceiling",()->8192);r.add("fragpicker.knowledge.index.enabled",()->false);
    }
    @AfterEach void cleanup(){for(long owner:owners)jdbc.update("DELETE FROM users WHERE id=?",owner);}
    @AfterAll static void drop()throws Exception{try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}}
    long owner(){var u=new UserAccount();String n="rev_"+UUID.randomUUID().toString().substring(0,12);u.setUsername(n);u.setUsernameNormalized(n);u.setPasswordHash("fixture-placeholder");users.insert(u);owners.add(u.getId());return u.getId();}
    SegmentService.Saved source(long owner,String text){
        var v=submissions.submit(owner,UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID(),null));
        knowledge.insert(v.fragmentId(),owner,5000,"原摘要","[]");
        if(text!=null)knowledge.insertSentence(v.fragmentId(),owner,0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,1000,3000,text));
        jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",v.fragmentId());
        return segments.save(owner,new SegmentService.Draft(v.fragmentId(),1000L,3000L,"我的知识笔记"));
    }
    ReviewCardService.Create draft(long segment){return new ReviewCardService.Create(segment,UUID.randomUUID().toString(),"怎样安排复习？","根据回忆表现安排。");}
    ReviewCardService.Card create(long owner,long segment){return cards.create(owner,draft(segment)).detail().card();}
    void code(Runnable work,HttpStatus status,String code){assertThatThrownBy(work::run).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.status()).isEqualTo(status);assertThat(e.code()).isEqualTo(code);});}

    static com.sun.net.httpserver.HttpServer server;
    static final java.util.concurrent.atomic.AtomicInteger calls=new java.util.concurrent.atomic.AtomicInteger(),status=new java.util.concurrent.atomic.AtomicInteger(200);
    static final java.util.concurrent.atomic.AtomicReference<Runnable> onCall=new java.util.concurrent.atomic.AtomicReference<>(()->{});
    static volatile boolean missingUsage=false;
    static volatile String draftPayload="{\"items\":[]}";
    static synchronized com.sun.net.httpserver.HttpServer provider(){
        if(server!=null)return server;
        try{server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange->{calls.incrementAndGet();exchange.getRequestBody().readAllBytes();onCall.get().run();
                String body="{\"id\":\"fixture\",\"object\":\"chat.completion\",\"model\":\"review-fixture\",\"choices\":[{\"index\":0,\"finish_reason\":\"stop\",\"message\":{\"role\":\"assistant\",\"content\":"+new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(draftPayload)+"}}]"+(missingUsage?"":",\"usage\":{\"prompt_tokens\":100,\"completion_tokens\":50,\"total_tokens\":150}")+"}";
                byte[] bytes=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(status.get(),bytes.length);try(var out=exchange.getResponseBody()){out.write(bytes);}});server.start();return server;
        }catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    @BeforeEach void resetProvider(){calls.set(0);status.set(200);missingUsage=false;draftPayload="{\"items\":[]}";onCall.set(()->{});}
    @AfterAll static void stopProvider(){if(server!=null)server.stop(0);}
    record Input(long owner,ReviewGenerationMapper.Row job,ReviewGenerationQueue.Lease lease,String price){}
    Input ready(){long owner=owner();var p=previews.preview(owner,source(owner,TEXT).id());var job=queue.enqueue(owner,UUID.randomUUID().toString(),new ReviewGenerationQueue.Confirmation(p.segmentId(),p.inputFingerprint(),p.budget().currentQuote().fingerprint(),true));return new Input(owner,job,queue.claim().orElseThrow(),p.budget().currentQuote().fingerprint());}
    int usageCount(long owner){return jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE user_id=?",Integer.class,owner);}
    record Identity(long id,HttpHeaders headers){}
    Identity identity(){
        var credentials=Map.of("username","ra_"+UUID.randomUUID().toString().replace("-","").substring(0,10),"password","Integration-password-123");
        var registered=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class);assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.CREATED);long owner=registered.getBody().path("id").asLong();assertThat(owner).isPositive();owners.add(owner);
        var token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();var h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);return new Identity(owner,h);
    }
    Map<String,Object> body(Identity who){var p=previews.preview(who.id(),source(who.id(),TEXT).id());return new HashMap<>(Map.of("segmentId",p.segmentId(),"inputFingerprint",p.inputFingerprint(),"pricingFingerprint",p.budget().currentQuote().fingerprint(),"confirmed",true));}
    org.springframework.http.ResponseEntity<JsonNode> submit(Identity who,Map<String,Object> body,String key){var h=new HttpHeaders();h.putAll(who.headers());if(key!=null)h.set("Idempotency-Key",key);return http.exchange("/api/v1/reviews/drafts/jobs",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class);}
    org.springframework.http.ResponseEntity<JsonNode> get(Identity who,String path){return http.exchange("/api/v1/reviews/drafts/"+path,HttpMethod.GET,new HttpEntity<>(who.headers()),JsonNode.class);}
    @Test void publicConfirmedTaskExecutesAndReturnsOnlyValidatedDraftProjection(){
        var who=identity();var body=body(who);body.put("userId",owner());String key=UUID.randomUUID().toString();
        var response=submit(who,body,key);assertThat(response.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");long id=response.getBody().path("id").asLong();assertThat(calls.get()).isZero();
        assertThat(submit(who,body,key).getBody().path("id").asLong()).isEqualTo(id);
        draftPayload="""
            {"items":[{"kind":"QUESTION_ANSWER","question":"如何安排复习？","answer":"根据回忆表现安排。","options":[],"correctIndex":null,"code":null,"sourceIndex":0,"quote":"间隔重复需要根据回忆表现安排下一次复习。"}]}
            """;
        worker.runOnce();var detail=get(who,"jobs/"+id);assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(detail.getBody().path("job").path("state").asText()).isEqualTo("SUCCEEDED");assertThat(detail.getBody().path("evidenceStatus").asText()).isEqualTo("CURRENT");assertThat(detail.getBody().path("drafts").path("items")).hasSize(1);assertThat(detail.getBody().path("drafts").path("reviewRequired").asBoolean()).isTrue();
        assertThat(detail.getBody().toString()).doesNotContain("inputJson","responseText","leaseToken","userId","fixture-only","password");assertThat(calls.get()).isOne();assertThat(usageCount(who.id())).isOne();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_cards WHERE user_id=?",Integer.class,who.id())).isZero();
        assertThat(get(who,"capabilities").getBody().path("enabled").asBoolean()).isTrue();
    }
    @Test void httpRejectsUnconfirmedFractionalCoercedForeignAndStaleSubmissions(){
        var a=identity();var b=identity();var body=body(a);String key=UUID.randomUUID().toString();
        assertThat(submit(a,body,null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        body.put("confirmed",false);assertThat(submit(a,body,key).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        body.put("confirmed","true");assertThat(submit(a,body,key).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        body.put("confirmed",true);Object segment=body.get("segmentId");body.put("segmentId",1.5);assertThat(submit(a,body,key).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);body.put("segmentId",segment);
        assertThat(submit(b,body,key).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        body.put("pricingFingerprint","a".repeat(64));assertThat(submit(a,body,key).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(http.getForEntity("/api/v1/reviews/drafts/jobs",JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);assertThat(calls.get()).isZero();
    }
    @Test void jobOwnershipKeysetPageCancellationAndIdempotencyAreEnforced(){
        var a=identity();var b=identity();var body=body(a);String key=UUID.randomUUID().toString();long id=submit(a,body,key).getBody().path("id").asLong();
        assertThat(get(b,"jobs/"+id).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);assertThat(get(b,"jobs").getBody().path("items")).isEmpty();
        var other=body(b);submit(b,other,UUID.randomUUID().toString());submit(a,body,UUID.randomUUID().toString());
        var page=get(a,"jobs?limit=1").getBody();assertThat(page.path("items")).hasSize(1);assertThat(page.path("nextAfter").asLong()).isEqualTo(id);assertThat(get(a,"jobs?limit=1&after="+id).getBody().path("items")).hasSize(1);
        assertThat(get(a,"jobs?limit=51").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        String path="/api/v1/reviews/drafts/jobs/"+id+"/cancel";
        assertThat(http.postForEntity(path,new HttpEntity<>(Map.of("expectedRevision",1),b.headers()),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.postForEntity(path,new HttpEntity<>(Map.of("expectedRevision",0),a.headers()),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.postForEntity(path,new HttpEntity<>(Map.of("expectedRevision",99),a.headers()),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        var cancelled=http.postForEntity(path,new HttpEntity<>(Map.of("expectedRevision",1),a.headers()),JsonNode.class);assertThat(cancelled.getBody().path("state").asText()).isEqualTo("CANCELLED");
        assertThat(http.postForEntity(path,new HttpEntity<>(Map.of("expectedRevision",1),a.headers()),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(submit(a,body,key).getBody().path("state").asText()).isEqualTo("CANCELLED");body.put("inputFingerprint","a".repeat(64));assertThat(submit(a,body,key).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);assertThat(calls.get()).isZero();
    }
    @Test void publishedDraftsAreWithheldAfterEvidenceChangesOrInvalidResponse(){
        var a=identity();long id=submit(a,body(a),UUID.randomUUID().toString()).getBody().path("id").asLong();worker.runOnce();var job=jobs.get(a.id(),id);
        jdbc.update("UPDATE review_generation_jobs SET response_text='invalid' WHERE id=?",id);assertThat(get(a,"jobs/"+id).getBody().path("evidenceStatus").asText()).isEqualTo("INVALID_RESPONSE");
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",job.fragmentId());var stale=get(a,"jobs/"+id).getBody();assertThat(stale.path("evidenceStatus").asText()).isEqualTo("STALE");assertThat(stale.path("drafts").isNull()).isTrue();
        segments.remove(a.id(),job.segmentId());assertThat(get(a,"jobs/"+id).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);assertThat(calls.get()).isOne();
    }
    @Test void disablingCapabilityStillAllowsExactReplayAndReadsWithoutNewWork(){
        var a=identity();var body=body(a);String key=UUID.randomUUID().toString();long id=submit(a,body,key).getBody().path("id").asLong();
        // Explicit alternate operator configuration; queue still supplies the transactional owner/idempotency fence.
        var disabled=new ReviewGenerationJobService(queue,jobs,users,previews,new ReviewGenerationSettings(false,null),new com.fasterxml.jackson.databind.ObjectMapper());
        var c=new ReviewGenerationQueue.Confirmation(((Number)body.get("segmentId")).longValue(),body.get("inputFingerprint").toString(),body.get("pricingFingerprint").toString(),true);
        assertThat(disabled.submit(a.id(),key,c).id()).isEqualTo(id);code(()->disabled.submit(a.id(),UUID.randomUUID().toString(),c),HttpStatus.CONFLICT,"REVIEW_GENERATION_DISABLED");assertThat(disabled.get(a.id(),id).job().id()).isEqualTo(id);assertThat(calls.get()).isZero();
    }
    @Test void budgetUpdateWakesOnlyOwnWaitingJobsWithoutSpending(){
        var a=ready();var budget=ledger.budget(a.owner());ledger.update(a.owner(),new com.fragpicker.usage.UsageLedgerService.Change(0L,true,0,null,budget.currentQuote().fingerprint(),false));queue.failed(a.lease(),"AI_BUDGET_CALL_LIMIT",java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusDays(1));
        budget=ledger.budget(a.owner());ledger.update(a.owner(),new com.fragpicker.usage.UsageLedgerService.Change(budget.policy().revision(),true,2,null,budget.currentQuote().fingerprint(),false));assertThat(jobs.get(a.owner(),a.job().id()).dueAt()).isBefore(java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(1));assertThat(calls.get()).isZero();worker.runOnce();assertThat(jobs.get(a.owner(),a.job().id()).state()).isEqualTo("SUCCEEDED");assertThat(calls.get()).isOne();
    }
    @Test void interruptedAndSourceDeletedReceiptsReconcileButLiveLeaseIsNotTouched(){
        var a=ready();var ticket=ledger.admitReview(a.lease(),a.price(),100);jdbc.update("UPDATE model_usage SET created_at=TIMESTAMPADD(MINUTE,-11,UTC_TIMESTAMP(3)) WHERE id=?",ticket.id());
        worker.runOnce();assertThat(ledger.get(a.owner(),ticket.id()).state()).isEqualTo("STARTED");assertThat(calls.get()).isZero();
        segments.remove(a.owner(),a.job().segmentId());worker.runOnce();assertThat(ledger.get(a.owner(),ticket.id()).state()).isEqualTo("UNKNOWN");assertThat(ledger.get(a.owner(),ticket.id()).reason()).isEqualTo("REVIEW_CALL_INTERRUPTED");
        ledger.finishReview(a.owner(),ticket.id(),100L,50L,1,null);assertThat(ledger.get(a.owner(),ticket.id()).state()).isEqualTo("REPORTED");worker.runOnce();assertThat(calls.get()).isZero();
    }
    @Test void publicSuccessRejectsCancellationAndPollingNeverRegenerates(){
        var a=identity();long id=submit(a,body(a),UUID.randomUUID().toString()).getBody().path("id").asLong();worker.runOnce();var row=jobs.get(a.id(),id);
        assertThat(http.postForEntity("/api/v1/reviews/drafts/jobs/"+id+"/cancel",new HttpEntity<>(Map.of("expectedRevision",row.revision()),a.headers()),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);worker.runOnce();assertThat(calls.get()).isOne();
    }
    @Test void enabledWorkerHasARealScheduledTaskRegistered(){
        assertThat(scheduling.getScheduledTasks()).anyMatch(task->task.getTask().getRunnable().toString().contains("ReviewGenerationWorker.runOnce"));
    }

}

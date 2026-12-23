package com.fragpicker.learning.action;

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
class ActionAiApiIntegrationTest {
    private static final String SCHEMA="fragpicker_action_ai_api_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="间隔重复需要根据回忆表现安排下一次复习。";
    @Autowired com.fragpicker.usage.UsageLedgerService ledger;
    @Autowired ActionAiUsageGateway gateway;
    @Autowired ActionAiQueue queue;
    @Autowired ActionAiMapper jobs;
    @Autowired ActionAiPreviewService previews;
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
        r.add("fragpicker.actions.ai.enabled",()->true);r.add("fragpicker.actions.ai.poll-delay",()->"1h");
        r.add("fragpicker.integrations.chat.enabled",()->true);
        r.add("fragpicker.integrations.chat.api-key",()->"fixture-only-not-a-secret");r.add("fragpicker.integrations.chat.model",()->"action-ai-fixture");
        r.add("fragpicker.integrations.chat.base-url",()->"http://127.0.0.1:"+provider().getAddress().getPort()+"/v1");
        r.add("fragpicker.integrations.chat.timeout",()->"2s");r.add("fragpicker.integrations.chat.max-output-tokens",()->256);
        r.add("fragpicker.usage.pricing-model",()->"action-ai-fixture");r.add("fragpicker.usage.input-per-million",()->"1");r.add("fragpicker.usage.output-per-million",()->"2");r.add("fragpicker.usage.input-token-ceiling",()->8192);r.add("fragpicker.knowledge.index.enabled",()->false);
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
    void code(Runnable work,HttpStatus status,String code){assertThatThrownBy(work::run).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.status()).isEqualTo(status);assertThat(e.code()).isEqualTo(code);});}

    @Autowired ActionAiResponseStore responses;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
    @Autowired dev.langchain4j.model.chat.ChatModel model;
    @Autowired com.fragpicker.integration.chat.ChatModelProperties chat;
    static com.sun.net.httpserver.HttpServer server;
    static final java.util.concurrent.atomic.AtomicInteger calls=new java.util.concurrent.atomic.AtomicInteger(),status=new java.util.concurrent.atomic.AtomicInteger(200);
    static final java.util.concurrent.atomic.AtomicReference<Runnable> onCall=new java.util.concurrent.atomic.AtomicReference<>(()->{});
    static final java.util.concurrent.atomic.AtomicReference<JsonNode> request=new java.util.concurrent.atomic.AtomicReference<>();
    static volatile boolean missingUsage=false,mismatchedUsage=false,overrun=false;
    static volatile String payload="{\"actions\":[]}";
    static synchronized com.sun.net.httpserver.HttpServer provider(){
        if(server!=null)return server;
        try{server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange->{
                calls.incrementAndGet();var json=new com.fasterxml.jackson.databind.ObjectMapper();request.set(json.readTree(exchange.getRequestBody()));onCall.get().run();
                var result=new LinkedHashMap<String,Object>();result.put("id","fixture-action-ai");result.put("object","chat.completion");result.put("model","action-ai-fixture");
                result.put("choices",List.of(Map.of("index",0,"finish_reason","stop","message",Map.of("role","assistant","content",payload))));
                if(!missingUsage)result.put("usage",Map.of("prompt_tokens",100,"completion_tokens",overrun?300:50,"total_tokens",mismatchedUsage?999:overrun?400:150));
                byte[] bytes=json.writeValueAsBytes(result);exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(status.get(),bytes.length);try(var out=exchange.getResponseBody()){out.write(bytes);}
            });server.start();return server;
        }catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    @BeforeEach void reset(){calls.set(0);status.set(200);missingUsage=false;mismatchedUsage=false;overrun=false;payload="{\"actions\":[]}";onCall.set(()->{});request.set(null);}
    @AfterAll static void stopProvider(){if(server!=null)server.stop(0);}
    record Input(long owner,ActionAiMapper.Row job,ActionAiQueue.Lease lease,String price){}
    Input ready(){return ready("我的理解：根据回忆表现安排复习。");}
    Input ready(String text){long owner=owner();return ready(owner,text);}
    Input ready(long owner,String text){var p=previews.preview(owner,source(owner,TEXT).id(),text);String price=ledger.budget(owner).currentQuote().fingerprint();var job=queue.enqueue(owner,UUID.randomUUID().toString(),new ActionAiQueue.Confirmation(p.segmentId(),text,p.inputFingerprint(),price,true));return new Input(owner,job,queue.claim().orElseThrow(),price);}
    int usageCount(long owner){return jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE user_id=?",Integer.class,owner);}
    com.fragpicker.usage.UsageMapper.Entry receipt(Input i){return ledger.get(i.owner(),jobs.get(i.owner(),i.job().id()).usageId());}
    void budget(long owner,int calls,java.math.BigDecimal cost){var b=ledger.budget(owner);ledger.update(owner,new com.fragpicker.usage.UsageLedgerService.Change(b.policy().revision(),true,calls,cost,b.currentQuote().fingerprint(),false));}
    @Autowired ActionAiApprovalService approvals;
    @Autowired ActionService actions;
    @Autowired ActionMapper actionData;
    @Autowired ActionAiWorker worker;
    @Autowired ActionAiJobService api;
    @Autowired org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor scheduling;
    record Identity(long id,HttpHeaders headers){}
    Identity identity(){
        var credentials=Map.of("username","fa_"+UUID.randomUUID().toString().replace("-","").substring(0,10),"password","Integration-password-123");
        var registered=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class);assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.CREATED);long owner=registered.getBody().path("id").asLong();owners.add(owner);
        var token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();var h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);return new Identity(owner,h);
    }
    static final String LEARNER="我的理解：根据回忆表现安排复习。";
    Map<String,Object> body(Identity who){var p=previews.preview(who.id(),source(who.id(),TEXT).id(),LEARNER);return new HashMap<>(Map.of("segmentId",p.segmentId(),"goal",LEARNER,"inputFingerprint",p.inputFingerprint(),"pricingFingerprint",p.budget().currentQuote().fingerprint(),"confirmed",true));}
    org.springframework.http.ResponseEntity<JsonNode> submit(Identity who,Map<String,Object> body,String key){var h=new HttpHeaders();h.putAll(who.headers());if(key!=null)h.set("Idempotency-Key",key);return http.exchange("/api/v1/actions/ai/jobs",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class);}
    org.springframework.http.ResponseEntity<JsonNode> get(Identity who,String path){return http.exchange("/api/v1/actions/ai/"+path,HttpMethod.GET,new HttpEntity<>(who.headers()),JsonNode.class);}
    org.springframework.http.ResponseEntity<JsonNode> cancel(Identity who,long id,Object revision){return http.postForEntity("/api/v1/actions/ai/jobs/"+id+"/cancel",new HttpEntity<>(Map.of("expectedRevision",revision),who.headers()),JsonNode.class);}
    @Test void confirmedHttpTaskExecutesToOwnedAnchoredFeedbackAndRealFeeReceipt(){
        var who=identity();var body=body(who);body.put("userId",owner());String key=UUID.randomUUID().toString();var posted=submit(who,body,key);
        assertThat(posted.getStatusCode()).isEqualTo(HttpStatus.ACCEPTED);assertThat(posted.getHeaders().getCacheControl()).isEqualTo("no-store");long id=posted.getBody().path("id").asLong();assertThat(calls.get()).isZero();assertThat(posted.getBody().toString()).doesNotContain(LEARNER,"goal");assertThat(submit(who,body,key).getBody().path("id").asLong()).isEqualTo(id);
        payload=proposal();
        worker.runOnce();var detail=get(who,"jobs/"+id);assertThat(detail.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(detail.getHeaders().getCacheControl()).isEqualTo("no-store");var d=detail.getBody();
        assertThat(d.path("job").path("state").asText()).isEqualTo("SUCCEEDED");assertThat(d.path("job").path("chargesMayHaveOccurred").asBoolean()).isTrue();assertThat(d.path("goal").asText()).isEqualTo(LEARNER);assertThat(d.path("evidenceStatus").asText()).isEqualTo("CURRENT");assertThat(d.path("drafts").path("items")).hasSize(1);assertThat(d.path("drafts").path("reviewRequired").asBoolean()).isTrue();assertThat(d.path("drafts").path("persisted").asBoolean()).isFalse();
        assertThat(d.toString()).doesNotContain("inputJson","responseText","leaseToken","userId","fixture-only","password");assertThat(api.get(who.id(),id).toString()).doesNotContain(LEARNER,TEXT);assertThat(calls.get()).isOne();assertThat(usageCount(who.id())).isOne();assertThat(jdbc.queryForObject("SELECT purpose FROM model_usage WHERE user_id=?",String.class,who.id())).isEqualTo("ACTION_GENERATE");assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_events WHERE user_id=?",Integer.class,who.id())).isZero();
        assertThat(get(who,"capabilities").getBody().path("enabled").asBoolean()).isTrue();
    }
    @Test void httpRejectsMissingConsentCoercedTypesForeignScopeAndChangedExplanation(){
        var a=identity();var b=identity();var body=body(a);String key=UUID.randomUUID().toString();
        assertThat(submit(a,body,null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);body.put("confirmed",false);assertThat(submit(a,body,key).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);body.put("confirmed","true");assertThat(submit(a,body,key).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);body.put("confirmed",true);
        for(String field:List.of("segmentId","goal","inputFingerprint","pricingFingerprint")){
            Object saved=body.get(field);body.put(field,field.equals("segmentId")?1.5:123);assertThat(submit(a,body,key).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);body.put(field,saved);
        }
        assertThat(submit(b,body,key).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);body.put("goal",LEARNER+"改变");assertThat(submit(a,body,key).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);body.put("goal",LEARNER);body.put("pricingFingerprint","a".repeat(64));assertThat(submit(a,body,key).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        for(String path:List.of("jobs","capabilities"))assertThat(http.getForEntity("/api/v1/actions/ai/"+path,JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);assertThat(calls.get()).isZero();assertThat(usageCount(a.id())).isZero();
    }
    @Test void ownerScopedKeysetPagesDoNotExposeExplanationAndCancellationIsVersioned(){
        var a=identity();var b=identity();var body=body(a);String key=UUID.randomUUID().toString();long id=submit(a,body,key).getBody().path("id").asLong();submit(a,body,UUID.randomUUID().toString());submit(b,body(b),UUID.randomUUID().toString());
        assertThat(get(b,"jobs/"+id).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);assertThat(cancel(b,id,1).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        var page=get(a,"jobs?limit=1").getBody();assertThat(page.path("items")).hasSize(1);assertThat(page.path("nextAfter").asLong()).isEqualTo(id);assertThat(page.toString()).doesNotContain(LEARNER,"goal","inputJson");assertThat(get(a,"jobs?limit=1&after="+id).getBody().path("items")).hasSize(1);assertThat(get(a,"jobs?limit=51").getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(cancel(a,id,0).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);assertThat(cancel(a,id,1.5).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);assertThat(cancel(a,id,99).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);assertThat(cancel(a,id,1).getBody().path("state").asText()).isEqualTo("CANCELLED");assertThat(cancel(a,id,1).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(submit(a,body,key).getBody().path("state").asText()).isEqualTo("CANCELLED");body.put("goal",LEARNER+"替换");assertThat(submit(a,body,key).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);assertThat(calls.get()).isZero();
    }
    @Test void malformedResponseSnapshotAndStaleSourcesAreWithheldWithoutRollbackPoisoning(){
        var who=identity();long id=submit(who,body(who),UUID.randomUUID().toString()).getBody().path("id").asLong();worker.runOnce();var row=jobs.get(who.id(),id);
        jdbc.update("UPDATE action_ai_jobs SET response_text='invalid' WHERE id=?",id);var invalid=get(who,"jobs/"+id);assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(invalid.getBody().path("evidenceStatus").asText()).isEqualTo("INVALID_RESPONSE");assertThat(invalid.getBody().path("drafts").isNull()).isTrue();
        jdbc.update("UPDATE action_ai_jobs SET response_text=?,input_json=JSON_SET(input_json,'$.goal','tampered') WHERE id=?",payload,id);var snapshot=get(who,"jobs/"+id);assertThat(snapshot.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(snapshot.getBody().path("evidenceStatus").asText()).isEqualTo("INVALID_SNAPSHOT");assertThat(snapshot.getBody().path("goal").isNull()).isTrue();
        jdbc.update("UPDATE action_ai_jobs SET input_json=? WHERE id=?",row.inputJson(),id);jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",row.fragmentId());var stale=get(who,"jobs/"+id);assertThat(stale.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(stale.getBody().path("evidenceStatus").asText()).isEqualTo("STALE");assertThat(stale.getBody().path("drafts").isNull()).isTrue();assertThat(stale.getBody().path("goal").asText()).isEqualTo(LEARNER);
        segments.remove(who.id(),row.segmentId());assertThat(get(who,"jobs/"+id).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);assertThat(calls.get()).isOne();
    }
    @Test void disabledOperatorConfigurationAllowsExactReplayReadsAndCancelButNoNewTask(){
        var who=identity();var body=body(who);String key=UUID.randomUUID().toString();long id=submit(who,body,key).getBody().path("id").asLong();
        var disabled=new ActionAiJobService(queue,jobs,users,new ActionAiSettings(false,null),ledger,json);var c=new ActionAiQueue.Confirmation(((Number)body.get("segmentId")).longValue(),LEARNER,body.get("inputFingerprint").toString(),body.get("pricingFingerprint").toString(),true);
        assertThat(disabled.submit(who.id(),key,c).id()).isEqualTo(id);code(()->disabled.submit(who.id(),UUID.randomUUID().toString(),c),HttpStatus.CONFLICT,"ACTION_AI_DISABLED");assertThat(disabled.get(who.id(),id).goal()).isEqualTo(LEARNER);assertThat(disabled.cancel(who.id(),id,1L).state()).isEqualTo("CANCELLED");assertThat(calls.get()).isZero();
    }
    @Test void budgetWaitAndExplicitBudgetWakeExecuteOnlyWhenWorkerTicks(){
        var who=identity();budget(who.id(),0,null);long id=submit(who,body(who),UUID.randomUUID().toString()).getBody().path("id").asLong();worker.runOnce();
        var waiting=get(who,"jobs/"+id).getBody();assertThat(waiting.path("job").path("state").asText()).isEqualTo("BUDGET_WAIT");assertThat(waiting.path("job").path("chargesMayHaveOccurred").asBoolean()).isFalse();assertThat(waiting.path("drafts").isNull()).isTrue();assertThat(calls.get()).isZero();assertThat(usageCount(who.id())).isZero();
        budget(who.id(),2,null);assertThat(calls.get()).isZero();worker.runOnce();assertThat(get(who,"jobs/"+id).getBody().path("job").path("state").asText()).isEqualTo("SUCCEEDED");assertThat(calls.get()).isOne();
    }
    @Test void enabledWorkerIsActuallyRegisteredForScheduling(){assertThat(scheduling.getScheduledTasks()).anyMatch(t->t.getTask().getRunnable().toString().contains("ActionAiWorker.runOnce"));}
    @Test void unknownProviderOutcomeIsNotAutomaticallyRetriedOrRepresentedAsFree(){
        var who=identity();long id=submit(who,body(who),UUID.randomUUID().toString()).getBody().path("id").asLong();status.set(500);worker.runOnce();var d=get(who,"jobs/"+id).getBody();
        assertThat(d.path("job").path("state").asText()).isEqualTo("UNKNOWN");assertThat(d.path("job").path("chargesMayHaveOccurred").asBoolean()).isTrue();assertThat(d.path("drafts").isNull()).isTrue();assertThat(jdbc.queryForObject("SELECT state FROM model_usage WHERE user_id=?",String.class,who.id())).isEqualTo("UNKNOWN");worker.runOnce();assertThat(calls.get()).isOne();
    }
    @Test void savedCheckpointRecoversOnNewLeaseWithoutAnotherModelCall(){
        var i=ready();gateway.generate(i.lease(),i.price());jdbc.update("UPDATE action_ai_jobs SET lease_expires_at='2000-01-01',pricing_hash=REPEAT('a',64) WHERE id=?",i.job().id());worker.runOnce();
        assertThat(jobs.get(i.owner(),i.job().id()).state()).isEqualTo("SUCCEEDED");assertThat(queue.complete(i.lease())).isFalse();assertThat(calls.get()).isOne();assertThat(usageCount(i.owner())).isOne();
    }
    @Test void malformedModelResponseFailsWithOneRealMeteredSdkCall(){
        var who=identity();long id=submit(who,body(who),UUID.randomUUID().toString()).getBody().path("id").asLong();payload="invalid";worker.runOnce();var d=get(who,"jobs/"+id).getBody();assertThat(d.path("job").path("state").asText()).isEqualTo("FAILED");assertThat(d.path("job").path("errorCode").asText()).isEqualTo("ACTION_AI_RESPONSE_INVALID");assertThat(d.path("drafts").isNull()).isTrue();worker.runOnce();assertThat(calls.get()).isOne();assertThat(jdbc.queryForObject("SELECT state FROM model_usage WHERE user_id=?",String.class,who.id())).isEqualTo("REPORTED");
    }
    @Test void changedEvidenceDuringNetworkCannotPublishAsCurrentFeedback(){
        var who=identity();long id=submit(who,body(who),UUID.randomUUID().toString()).getBody().path("id").asLong();var job=jobs.get(who.id(),id);onCall.set(()->jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",job.fragmentId()));worker.runOnce();
        var d=get(who,"jobs/"+id).getBody();assertThat(d.path("job").path("state").asText()).isEqualTo("FAILED");assertThat(d.path("job").path("errorCode").asText()).isEqualTo("ACTION_AI_INPUT_CHANGED");assertThat(d.path("drafts").isNull()).isTrue();assertThat(jdbc.queryForObject("SELECT state FROM model_usage WHERE user_id=?",String.class,who.id())).isEqualTo("REPORTED");assertThat(calls.get()).isOne();
    }
    @Test void cancellationDuringNetworkWinsAndKeepsPaidPossibilityVisible(){
        var who=identity();long id=submit(who,body(who),UUID.randomUUID().toString()).getBody().path("id").asLong();onCall.set(()->{var r=jobs.get(who.id(),id);api.cancel(who.id(),id,r.revision());});worker.runOnce();
        var d=get(who,"jobs/"+id).getBody();assertThat(d.path("job").path("state").asText()).isEqualTo("CANCELLED");assertThat(d.path("job").path("chargesMayHaveOccurred").asBoolean()).isTrue();assertThat(d.path("drafts").isNull()).isTrue();worker.runOnce();assertThat(calls.get()).isOne();
    }
    @Test void disabledOrDeletedOwnerCannotReadTheirHistoricalExplanation(){
        var who=identity();long id=submit(who,body(who),UUID.randomUUID().toString()).getBody().path("id").asLong();jdbc.update("UPDATE users SET enabled=FALSE WHERE id=?",who.id());assertThat(get(who,"jobs/"+id).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);assertThat(get(who,"jobs").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);code(()->api.get(who.id(),id),HttpStatus.UNAUTHORIZED,"SESSION_INVALID");jdbc.update("DELETE FROM users WHERE id=?",who.id());assertThat(get(who,"jobs/"+id).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);assertThat(calls.get()).isZero();
    }
    @Test void durableValidResponseSurvivesSettlementFailureWithoutRegeneration(){
        var who=identity();long id=submit(who,body(who),UUID.randomUUID().toString()).getBody().path("id").asLong();jdbc.execute("CREATE TRIGGER reject_action_ai_usage BEFORE UPDATE ON model_usage FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'");
        try{worker.runOnce();}finally{jdbc.execute("DROP TRIGGER reject_action_ai_usage");}
        var d=get(who,"jobs/"+id).getBody();assertThat(d.path("job").path("state").asText()).isEqualTo("SUCCEEDED");assertThat(d.path("evidenceStatus").asText()).isEqualTo("CURRENT");assertThat(calls.get()).isOne();assertThat(jdbc.queryForObject("SELECT state FROM model_usage WHERE user_id=?",String.class,who.id())).isEqualTo("STARTED");
        jdbc.update("UPDATE model_usage SET created_at=TIMESTAMPADD(MINUTE,-11,UTC_TIMESTAMP(3)) WHERE user_id=?",who.id());worker.runOnce();assertThat(jdbc.queryForObject("SELECT state FROM model_usage WHERE user_id=?",String.class,who.id())).isEqualTo("UNKNOWN");assertThat(calls.get()).isOne();
    }
    @Test void lostResponseCheckpointNeverLeadsToASecondNetworkCall(){
        var who=identity();long id=submit(who,body(who),UUID.randomUUID().toString()).getBody().path("id").asLong();jdbc.execute("CREATE TRIGGER reject_action_ai_checkpoint BEFORE UPDATE ON action_ai_jobs FOR EACH ROW BEGIN IF NEW.call_state='RESPONSE_SAVED' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'; END IF; END");
        try{worker.runOnce();}finally{jdbc.execute("DROP TRIGGER reject_action_ai_checkpoint");}
        assertThat(get(who,"jobs/"+id).getBody().path("job").path("state").asText()).isEqualTo("UNKNOWN");assertThat(jdbc.queryForObject("SELECT state FROM model_usage WHERE user_id=?",String.class,who.id())).isEqualTo("REPORTED");worker.runOnce();assertThat(calls.get()).isOne();
    }
    @Test void queuedStaleEvidenceFailsWithoutAnyBillOrFabricatedFeedback(){
        var who=identity();long id=submit(who,body(who),UUID.randomUUID().toString()).getBody().path("id").asLong();var row=jobs.get(who.id(),id);jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",row.fragmentId());worker.runOnce();var d=get(who,"jobs/"+id).getBody();assertThat(d.path("job").path("state").asText()).isEqualTo("FAILED");assertThat(d.path("job").path("chargesMayHaveOccurred").asBoolean()).isFalse();assertThat(d.path("drafts").isNull()).isTrue();assertThat(calls.get()).isZero();assertThat(usageCount(who.id())).isZero();
    }
    @Test void pollingAndSuccessfulTaskCancellationNeverRegenerate(){
        var who=identity();long id=submit(who,body(who),UUID.randomUUID().toString()).getBody().path("id").asLong();worker.runOnce();var row=jobs.get(who.id(),id);assertThat(cancel(who,id,row.revision()).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        for(int n=0;n<3;n++){assertThat(get(who,"jobs/"+id).getBody().path("drafts").path("status").asText()).isEqualTo("NO_ACTION_SUGGESTION");worker.runOnce();}assertThat(calls.get()).isOne();assertThat(usageCount(who.id())).isOne();
    }
    String proposal(){return "{\"actions\":[{\"title\":\"实践间隔回顾\",\"steps\":\"回忆一个知识点并记录结果，再人工安排回顾。\",\"conditions\":[\"根据回忆表现\"],\"sourceIndex\":0,\"quote\":\""+TEXT+"\"}]}";}
    long succeeded(Identity who){payload=proposal();long id=submit(who,body(who),UUID.randomUUID().toString()).getBody().path("id").asLong();worker.runOnce();assertThat(jobs.get(who.id(),id).state()).isEqualTo("SUCCEEDED");return id;}
    ActionAiApprovalService.Approval approval(Identity who,long id){return new ActionAiApprovalService.Approval(UUID.randomUUID().toString(),jobs.get(who.id(),id).revision(),0L,null,null,null,true);}
    long count(String table,long owner){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE user_id=?",Long.class,owner);}
    @Test void secondExplicitConsentCreatesOnlyAnOpenSourceBoundModelTaskAndPreservesConditions(){var who=identity();long id=succeeded(who);assertThat(count("action_items",who.id())).isZero();var input=approval(who,id);var first=approvals.approve(who.id(),id,input);var a=first.detail().action();assertThat(a.origin()).isEqualTo("USER_REVIEWED_MODEL");assertThat(a.status()).isEqualTo("OPEN");assertThat(a.suggestionVersion()).isEqualTo(ActionModelDrafts.VERSION);assertThat(a.suggestionIndex()).isZero();assertThat(a.description()).contains("根据回忆表现","待核对");assertThat(count("action_model_origins",who.id())).isOne();assertThat(count("learning_events",who.id())).isZero();assertThat(approvals.approve(who.id(),id,input).detail().action().id()).isEqualTo(a.id());assertThat(count("action_items",who.id())).isOne();assertThat(calls.get()).isOne();}
    @Test void editedApprovalAndExactReplayAreDistinctFromGenerationAndNeverRebase(){var who=identity();long id=succeeded(who);var p=approval(who,id);var edit=new ActionAiApprovalService.Approval(p.requestKey(),p.jobRevision(),0L,"自己核对的任务","自己补充的条件",java.time.LocalDate.of(2027,1,1),true);var a=approvals.approve(who.id(),id,edit).detail().action();assertThat(a.title()).isEqualTo("自己核对的任务");assertThat(a.description()).isEqualTo("自己补充的条件");assertThat(a.dueDate()).isEqualTo(java.time.LocalDate.of(2027,1,1));code(()->approvals.approve(who.id(),id,p),HttpStatus.CONFLICT,"ACTION_REQUEST_REUSED");jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变更') WHERE fragment_id=?",a.fragmentId());assertThat(approvals.approve(who.id(),id,edit).detail().basisStatus()).isEqualTo("STALE");code(()->approvals.approve(who.id(),id,new ActionAiApprovalService.Approval(UUID.randomUUID().toString(),p.jobRevision(),0L,null,null,null,true)),HttpStatus.CONFLICT,"ACTION_AI_INPUT_CHANGED");assertThat(calls.get()).isOne();}
    @Test void approvalRequiresSuccessfulCurrentJobCurrentRevisionAndOwnedCandidate(){var who=identity();long id=submit(who,body(who),UUID.randomUUID().toString()).getBody().path("id").asLong();code(()->approvals.approve(who.id(),id,approval(who,id)),HttpStatus.CONFLICT,"ACTION_AI_JOB_CHANGED");payload=proposal();worker.runOnce();var p=approval(who,id);code(()->approvals.approve(who.id(),id,new ActionAiApprovalService.Approval(p.requestKey(),p.jobRevision()-1,0L,null,null,null,true)),HttpStatus.CONFLICT,"ACTION_AI_JOB_CHANGED");code(()->approvals.approve(who.id(),id,new ActionAiApprovalService.Approval(p.requestKey(),p.jobRevision(),1L,null,null,null,true)),HttpStatus.BAD_REQUEST,"INVALID_ACTION");code(()->approvals.approve(who.id(),id,new ActionAiApprovalService.Approval(p.requestKey(),p.jobRevision(),0L,null,null,null,false)),HttpStatus.BAD_REQUEST,"INVALID_ACTION");var other=identity();code(()->approvals.approve(other.id(),id,p),HttpStatus.NOT_FOUND,"ACTION_AI_JOB_UNAVAILABLE");assertThat(count("action_items",who.id())).isZero();}
    @Test void originPersistenceFailureRollsBackTaskAndRetryDoesNotCallTheModelAgain(){var who=identity();long id=succeeded(who);var input=approval(who,id);jdbc.execute("CREATE TRIGGER reject_action_origin BEFORE INSERT ON action_model_origins FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'");try{assertThatThrownBy(()->approvals.approve(who.id(),id,input)).isInstanceOf(RuntimeException.class);}finally{jdbc.execute("DROP TRIGGER reject_action_origin");}assertThat(count("action_items",who.id())).isZero();assertThat(count("action_model_origins",who.id())).isZero();approvals.approve(who.id(),id,input);assertThat(count("action_items",who.id())).isOne();assertThat(calls.get()).isOne();}
    @Test void concurrentSameApprovalIsIdempotentAndNoPracticeIsInferred()throws Exception{var who=identity();long id=succeeded(who);var p=approval(who,id);try(var pool=Executors.newFixedThreadPool(2)){var a=pool.submit(()->approvals.approve(who.id(),id,p));var b=pool.submit(()->approvals.approve(who.id(),id,p));assertThat(a.get(10,TimeUnit.SECONDS).detail().action().id()).isEqualTo(b.get(10,TimeUnit.SECONDS).detail().action().id());}assertThat(count("action_items",who.id())).isOne();assertThat(count("learning_events",who.id())).isZero();assertThat(calls.get()).isOne();}
    @Test void deletingApprovedTaskClearsModelOriginAndNeverRevivesOldApproval(){var who=identity();long id=succeeded(who);var p=approval(who,id);var a=approvals.approve(who.id(),id,p).detail().action();actions.delete(who.id(),a.id(),a.revision());assertThat(count("action_model_origins",who.id())).isZero();assertThat(actionData.getAction(who.id(),a.id()).suggestionFingerprint()).isNull();code(()->approvals.approve(who.id(),id,p),HttpStatus.GONE,"ACTION_DELETED");assertThat(jobs.get(who.id(),id).state()).isEqualTo("SUCCEEDED");}
    @Test void sourceDeletionCascadesPrivateJobsOriginsAndPracticeButRetainsNumericUsage(){var who=identity();long id=succeeded(who);var a=approvals.approve(who.id(),id,approval(who,id)).detail().action();actions.complete(who.id(),a.id(),new ActionCommands.Completion(UUID.randomUUID().toString(),1L,true,"用户实际提交的结果",true));assertThat(count("learning_events",who.id())).isOne();segments.remove(who.id(),a.segmentId());for(String table:List.of("action_ai_jobs","action_model_origins","action_items","learning_events"))assertThat(count(table,who.id())).as(table).isZero();assertThat(count("model_usage",who.id())).isOne();assertThat(calls.get()).isOne();}
    @Test void approvalHttpStrictNumbersBooleansAndIdentityCannotBeOverridden(){var who=identity();long id=succeeded(who);var headers=who.headers();var p=approval(who,id);var b=json.valueToTree(p);((com.fasterxml.jackson.databind.node.ObjectNode)b).put("confirmed","true");assertThat(http.postForEntity("/api/v1/actions/ai/jobs/"+id+"/actions",new HttpEntity<>(b,headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);((com.fasterxml.jackson.databind.node.ObjectNode)b).put("confirmed",true).put("candidateIndex",0.5);assertThat(http.postForEntity("/api/v1/actions/ai/jobs/"+id+"/actions",new HttpEntity<>(b,headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);((com.fasterxml.jackson.databind.node.ObjectNode)b).put("candidateIndex",0).put("userId",owner());var response=http.postForEntity("/api/v1/actions/ai/jobs/"+id+"/actions",new HttpEntity<>(b,headers),JsonNode.class);assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");assertThat(count("action_items",who.id())).isOne();}

}

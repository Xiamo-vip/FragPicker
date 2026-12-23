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
class ActionAiMeterIntegrationTest {
    private static final String SCHEMA="fragpicker_action_model_"+UUID.randomUUID().toString().replace("-","");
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
    @Test void actualSdkSeesCommittedUsageAndFenceBeforeNetworkAndPinsOwnPurposePrice(){
        var i=ready();onCall.set(()->{assertThat(jobs.get(i.owner(),i.job().id()).callState()).isEqualTo("STARTED");assertThat(usageCount(i.owner())).isOne();assertThat(receipt(i).state()).isEqualTo("STARTED");});
        var result=gateway.generate(i.lease(),i.price());assertThat(result.status()).isEqualTo("NO_ACTION_SUGGESTION");assertThat(result.persisted()).isFalse();assertThat(calls.get()).isOne();
        assertThat(jobs.get(i.owner(),i.job().id()).callState()).isEqualTo("RESPONSE_SAVED");assertThat(receipt(i).purpose()).isEqualTo("ACTION_GENERATE");assertThat(receipt(i).state()).isEqualTo("REPORTED");assertThat(receipt(i).estimatedCost()).isEqualByComparingTo("0.00020000");
        assertThat(request.get().path("max_tokens").asInt()).isEqualTo(256);assertThat(request.get().path("messages")).hasSize(2);assertThat(request.get().path("tools").isMissingNode() || request.get().path("tools").isEmpty()).isTrue();
        assertThat(request.get().path("messages").toString()).contains("goal",TEXT).doesNotContain("fragmentId","segmentId","userId");
        gateway.generate(i.lease(),"a".repeat(64));assertThat(calls.get()).isOne();assertThat(usageCount(i.owner())).isOne();assertThat(queue.complete(i.lease())).isTrue();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_events WHERE user_id=?",Integer.class,i.owner())).isZero();
    }
    @Test void callAndCostLimitsRejectBeforeNetworkUsageOrFence(){
        var i=ready();budget(i.owner(),0,null);assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);
        budget(i.owner(),10,new java.math.BigDecimal("0.0001"));assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);
        assertThat(calls.get()).isZero();assertThat(usageCount(i.owner())).isZero();assertThat(jobs.get(i.owner(),i.job().id()).callState()).isEqualTo("NOT_STARTED");
    }
    @Test void wrongPriceForeignOwnerExpiredLeaseAndChangedSourceNeverCall(){
        var i=ready();assertThatThrownBy(()->gateway.generate(new ActionAiQueue.Lease(owner(),i.job().id(),i.lease().token(),false),i.price())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->gateway.generate(i.lease(),"a".repeat(64))).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",i.job().fragmentId());assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(ApiException.class);
        var j=ready();jdbc.update("UPDATE action_ai_jobs SET lease_expires_at='2000-01-01' WHERE id=?",j.job().id());assertThatThrownBy(()->gateway.generate(j.lease(),j.price())).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);
        assertThat(calls.get()).isZero();assertThat(usageCount(i.owner())).isZero();assertThat(usageCount(j.owner())).isZero();
    }
    @Test void corruptedSnapshotIsBlockedByBothGatewayAndAtomicAdmission(){
        var i=ready();jdbc.update("UPDATE action_ai_jobs SET input_json=JSON_SET(input_json,'$.goal','替换的私有复述') WHERE id=?",i.job().id());
        assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(ApiException.class);assertThatThrownBy(()->ledger.admitActionAi(i.lease(),i.price(),100)).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);assertThat(calls.get()).isZero();assertThat(usageCount(i.owner())).isZero();
    }
    @Test void atomicFenceFailureRollsBackReservationAndDoesNotReachProvider(){
        var i=ready();jdbc.execute("CREATE TRIGGER reject_action_ai_fence BEFORE UPDATE ON action_ai_jobs FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'");
        try{assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(RuntimeException.class);}finally{jdbc.execute("DROP TRIGGER reject_action_ai_fence");}
        assertThat(calls.get()).isZero();assertThat(usageCount(i.owner())).isZero();assertThat(jobs.get(i.owner(),i.job().id()).callState()).isEqualTo("NOT_STARTED");
    }
    @Test void httpFailureRetainsUnknownAndNeverRetriesTheProvider(){
        var i=ready();status.set(500);assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(RuntimeException.class);assertThat(calls.get()).isOne();assertThat(receipt(i).state()).isEqualTo("UNKNOWN");
        assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);assertThat(calls.get()).isOne();
    }
    @Test void missingOrInconsistentTokensRemainUnknownUntilLatePurposeScopedSettlement(){
        for(boolean missing:List.of(true,false)){
            var i=ready();missingUsage=missing;mismatchedUsage=!missing;gateway.generate(i.lease(),i.price());assertThat(receipt(i).state()).isEqualTo("UNKNOWN");gateway.generate(i.lease(),i.price());
            ledger.finishReview(i.owner(),receipt(i).id(),100L,50L,10,null);assertThat(receipt(i).state()).isEqualTo("UNKNOWN");
            ledger.finishActionAi(i.owner(),receipt(i).id(),100L,50L,10,null);assertThat(receipt(i).state()).isEqualTo("REPORTED");assertThat(receipt(i).reason()).isEqualTo("LATE_ACTION_USAGE");
        }
        assertThat(calls.get()).isEqualTo(2);
    }
    @Test void duplicateInFlightRequestCannotReserveOrCallTwice()throws Exception{
        var i=ready();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        onCall.set(()->{entered.countDown();try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("fixture timeout");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}});
        try(var pool=Executors.newSingleThreadExecutor()){
            var first=pool.submit(()->gateway.generate(i.lease(),i.price()));try{assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);}finally{release.countDown();}first.get(10,TimeUnit.SECONDS);
        }
        assertThat(calls.get()).isOne();assertThat(usageCount(i.owner())).isOne();
    }
    @Test void independentTasksShareOneAtomicUserCallLimit()throws Exception{
        long owner=owner();var a=ready(owner,"我的理解A");var b=ready(owner,"我的理解B");budget(owner,1,null);var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var one=pool.submit(()->{gate.await();try{gateway.generate(a.lease(),a.price());return true;}catch(com.fragpicker.usage.UsageAdmissionFailure e){return false;}});
            var two=pool.submit(()->{gate.await();try{gateway.generate(b.lease(),b.price());return true;}catch(com.fragpicker.usage.UsageAdmissionFailure e){return false;}});gate.countDown();assertThat((one.get(10,TimeUnit.SECONDS)?1:0)+(two.get(10,TimeUnit.SECONDS)?1:0)).isOne();
        }
        assertThat(calls.get()).isOne();assertThat(usageCount(owner)).isOne();
    }
    @Test void cancellationDuringNetworkWinsButActualTokensStillSettle(){
        var i=ready();onCall.set(()->{var row=jobs.get(i.owner(),i.job().id());queue.cancel(i.owner(),row.id(),row.revision());});assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(IllegalStateException.class);
        assertThat(jobs.get(i.owner(),i.job().id()).state()).isEqualTo("CANCELLED");assertThat(jobs.get(i.owner(),i.job().id()).responseText()).isNull();assertThat(receipt(i).state()).isEqualTo("REPORTED");assertThat(calls.get()).isOne();
    }
    @Test void sourceChangeDuringNetworkBlocksPublicationWithoutHidingUsage(){
        var i=ready();onCall.set(()->jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",i.job().fragmentId()));gateway.generate(i.lease(),i.price());
        assertThat(queue.complete(i.lease())).isFalse();assertThat(jobs.get(i.owner(),i.job().id()).errorCode()).isEqualTo("ACTION_AI_INPUT_CHANGED");assertThat(receipt(i).state()).isEqualTo("REPORTED");assertThat(calls.get()).isOne();
    }
    @Test void invalidResponseCheckpointsAndChargesOnceButCannotBecomeFeedback(){
        var i=ready();payload="not valid json";assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(IllegalArgumentException.class);assertThat(jobs.get(i.owner(),i.job().id()).callState()).isEqualTo("RESPONSE_SAVED");assertThat(receipt(i).state()).isEqualTo("REPORTED");
        assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(IllegalArgumentException.class);assertThat(calls.get()).isOne();assertThat(queue.complete(i.lease())).isFalse();
    }
    @Test void semanticActionDraftAnchorsFullActualSourceWithoutCreatingTasksOrCompletion(){
        var i=ready();payload="{\"actions\":[{\"title\":\"实践间隔回顾\",\"steps\":\"对同一知识点进行回忆，再根据结果安排回顾。\",\"conditions\":[],\"sourceIndex\":0,\"quote\":\""+TEXT+"\"}]}";
        var result=gateway.generate(i.lease(),i.price());assertThat(result.items()).hasSize(1);assertThat(result.items().getFirst().source().startMs()).isEqualTo(1000);assertThat(result.evidenceValidation()).isEqualTo("FULL_WINDOW_LITERAL_MATCH_ONLY");assertThat(result.semanticSupport()).isEqualTo("NOT_ASSESSED");assertThat(result.reviewRequired()).isTrue();assertThat(queue.complete(i.lease())).isTrue();for(String table:List.of("action_items","learning_events","review_events"))assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE user_id=?",Integer.class,i.owner())).isZero();
    }
    @Test void checkpointFailureDoesNotPermitASecondPaidRequest(){
        var i=ready();jdbc.execute("CREATE TRIGGER reject_action_ai_response BEFORE UPDATE ON action_ai_jobs FOR EACH ROW BEGIN IF NEW.call_state='RESPONSE_SAVED' THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'; END IF; END");
        try{assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(RuntimeException.class);}finally{jdbc.execute("DROP TRIGGER reject_action_ai_response");}
        assertThat(jobs.get(i.owner(),i.job().id()).callState()).isEqualTo("STARTED");assertThat(receipt(i).state()).isEqualTo("REPORTED");assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);assertThat(calls.get()).isOne();
    }
    @Test void settlementFailureCanRecoverFromCheckpointWithoutCallingAgain(){
        var i=ready();jdbc.execute("CREATE TRIGGER reject_action_ai_settlement BEFORE UPDATE ON model_usage FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'");
        try{assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(RuntimeException.class);}finally{jdbc.execute("DROP TRIGGER reject_action_ai_settlement");}
        assertThat(jobs.get(i.owner(),i.job().id()).callState()).isEqualTo("RESPONSE_SAVED");assertThat(receipt(i).state()).isEqualTo("STARTED");gateway.generate(i.lease(),i.price());assertThat(calls.get()).isOne();ledger.finishActionAi(i.owner(),receipt(i).id(),100L,50L,10,null);assertThat(receipt(i).state()).isEqualTo("REPORTED");
    }
    @Test void orphanReconciliationRetainsReserveAndLateUsageNeverReexecutes(){
        var i=ready();ledger.admitActionAi(i.lease(),i.price(),100);jdbc.update("UPDATE model_usage SET created_at=TIMESTAMPADD(MINUTE,-11,UTC_TIMESTAMP(3)) WHERE user_id=?",i.owner());assertThat(responses.reconcileInterrupted()).isZero();
        jdbc.update("UPDATE action_ai_jobs SET lease_expires_at='2000-01-01' WHERE id=?",i.job().id());assertThat(responses.reconcileInterrupted()).isOne();assertThat(receipt(i).state()).isEqualTo("UNKNOWN");assertThat(responses.reconcileInterrupted()).isZero();assertThat(queue.claim()).isEmpty();assertThat(jobs.get(i.owner(),i.job().id()).state()).isEqualTo("UNKNOWN");
        ledger.finishActionAi(i.owner(),receipt(i).id(),100L,50L,10,null);assertThat(receipt(i).state()).isEqualTo("REPORTED");assertThat(calls.get()).isZero();
    }
    @Test void deletedSourceClearsSnapshotsButRetainsNumericUsageAndDeletedAccountIsNotRecreated(){
        var i=ready();onCall.set(()->jdbc.update("DELETE FROM fragments WHERE id=?",i.job().fragmentId()));assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(IllegalStateException.class);assertThat(jobs.get(i.owner(),i.job().id())).isNull();
        assertThat(jdbc.queryForObject("SELECT state FROM model_usage WHERE user_id=?",String.class,i.owner())).isEqualTo("REPORTED");assertThat(jdbc.queryForObject("SELECT fragment_id FROM model_usage WHERE user_id=?",Long.class,i.owner())).isNull();
        onCall.set(()->{});var j=ready();onCall.set(()->jdbc.update("DELETE FROM users WHERE id=?",j.owner()));assertThatThrownBy(()->gateway.generate(j.lease(),j.price())).isInstanceOf(IllegalStateException.class);assertThat(usageCount(j.owner())).isZero();assertThat(users.selectById(j.owner())).isNull();
    }
    @Test void outputOverrunBlocksFurtherPaidAdmissionUntilExplicitBudgetReview(){
        var i=ready();budget(i.owner(),10,null);overrun=true;gateway.generate(i.lease(),i.price());assertThat(receipt(i).state()).isEqualTo("OVERRUN");assertThat(ledger.budget(i.owner()).policy().blocked()).isTrue();
        var next=ready(i.owner(),"下一次理解");assertThatThrownBy(()->gateway.generate(next.lease(),next.price())).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);assertThat(calls.get()).isOne();
    }
    @Test void largeInputWithCostBudgetIsRejectedBeforeAnyCall(){
        var i=ready("字".repeat(1000));budget(i.owner(),10,new java.math.BigDecimal("1"));assertThatThrownBy(()->ledger.admitActionAi(i.lease(),i.price(),1000000)).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);assertThat(usageCount(i.owner())).isZero();assertThat(calls.get()).isZero();
    }
    @Test void budgetUpdateWakesUnstartedWaitingFeynmanTaskOnly(){
        var i=ready();queue.failed(i.lease(),"AI_BUDGET_CALL_LIMIT",jobs.now().plusDays(1));budget(i.owner(),1,null);assertThat(jobs.get(i.owner(),i.job().id()).state()).isEqualTo("BUDGET_WAIT");var lease=queue.claim().orElseThrow();gateway.generate(lease,i.price());assertThat(calls.get()).isOne();assertThat(usageCount(i.owner())).isOne();
    }
    @Test void atomicAdmissionRechecksEvidenceChangedAfterGatewayPreflight(){
        var i=ready();var racing=new ActionAiUsageGateway(ledger,jobs,queue,responses,json,chat,()->{jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'随后变化') WHERE fragment_id=?",i.job().fragmentId());return model;});
        assertThatThrownBy(()->racing.generate(i.lease(),i.price())).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);assertThat(calls.get()).isZero();assertThat(usageCount(i.owner())).isZero();assertThat(jobs.get(i.owner(),i.job().id()).callState()).isEqualTo("NOT_STARTED");
    }
}

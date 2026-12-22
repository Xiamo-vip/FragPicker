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
class ReviewGenerationMeterIntegrationTest {
    private static final String SCHEMA="fragpicker_review_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="间隔重复需要根据回忆表现安排下一次复习。";
    @Autowired ReviewCardService cards;
    @Autowired com.fragpicker.usage.UsageLedgerService ledger;
    @Autowired ReviewUsageGateway gateway;
    @Autowired ReviewGenerationExecutor executor;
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
    @Test void actualSdkCallSeesCommittedReservationAndStartedFenceAndSettlesOwnPurpose(){
        var input=ready();onCall.set(()->{assertThat(jobs.get(input.owner(),input.job().id()).callState()).isEqualTo("STARTED");assertThat(usageCount(input.owner())).isOne();assertThat(jdbc.queryForObject("SELECT state FROM model_usage WHERE user_id=?",String.class,input.owner())).isEqualTo("STARTED");});
        var result=gateway.generate(input.lease(),input.price());assertThat(result.reviewRequired()).isTrue();assertThat(calls.get()).isOne();
        var row=jobs.get(input.owner(),input.job().id());assertThat(row.callState()).isEqualTo("RESPONSE_SAVED");assertThat(row.usageId()).isNotNull();
        var receipt=ledger.get(input.owner(),row.usageId());assertThat(receipt.purpose()).isEqualTo("REVIEW_GENERATE");assertThat(receipt.state()).isEqualTo("REPORTED");assertThat(receipt.estimatedCost()).isEqualByComparingTo("0.00020000");
        gateway.generate(input.lease(),input.price());assertThat(calls.get()).isOne();assertThat(usageCount(input.owner())).isOne();
    }
    @Test void quotaAndChangedPriceStopBeforeNetworkOrUsage(){
        var i=ready();var b=ledger.budget(i.owner());ledger.update(i.owner(),new com.fragpicker.usage.UsageLedgerService.Change(0L,true,0,null,b.currentQuote().fingerprint(),false));
        assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);assertThat(calls.get()).isZero();assertThat(usageCount(i.owner())).isZero();assertThat(jobs.get(i.owner(),i.job().id()).callState()).isEqualTo("NOT_STARTED");
    }
    @Test void lostLeaseForeignOwnerAndChangedSourceNeverReserveOrCall(){
        var i=ready();var foreign=new ReviewGenerationQueue.Lease(owner(),i.job().id(),i.lease().token(),false);
        assertThatThrownBy(()->gateway.generate(foreign,i.price())).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->gateway.generate(i.lease(),"a".repeat(64))).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",i.job().fragmentId());assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);
        assertThat(calls.get()).isZero();assertThat(usageCount(i.owner())).isZero();
    }
    @Test void expiredAndAlreadyStartedLeasesCannotAdmitAgain(){
        var i=ready();jdbc.update("UPDATE review_generation_jobs SET lease_expires_at='2000-01-01' WHERE id=?",i.job().id());
        assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);assertThat(calls.get()).isZero();assertThat(usageCount(i.owner())).isZero();
    }
    @Test void fenceFailureRollsBackUsageAndDoesNotContactProvider(){
        var i=ready();jdbc.execute("CREATE TRIGGER reject_review_fence BEFORE UPDATE ON review_generation_jobs FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'");
        try{assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(RuntimeException.class);}finally{jdbc.execute("DROP TRIGGER reject_review_fence");}
        assertThat(calls.get()).isZero();assertThat(usageCount(i.owner())).isZero();assertThat(jobs.get(i.owner(),i.job().id()).callState()).isEqualTo("NOT_STARTED");
    }
    @Test void providerFailureIsUnknownAndRetryDoesNotCallTwice(){
        var i=ready();status.set(500);assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(RuntimeException.class);assertThat(calls.get()).isOne();
        var row=jobs.get(i.owner(),i.job().id());assertThat(ledger.get(i.owner(),row.usageId()).state()).isEqualTo("UNKNOWN");
        assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);assertThat(calls.get()).isOne();
    }
    @Test void missingTokensHoldUnknownReserveAndLateUsageCanReconcileWithoutReCall(){
        var i=ready();missingUsage=true;gateway.generate(i.lease(),i.price());var row=jobs.get(i.owner(),i.job().id());
        assertThat(ledger.get(i.owner(),row.usageId()).state()).isEqualTo("UNKNOWN");gateway.generate(i.lease(),i.price());assertThat(calls.get()).isOne();
        ledger.finishReview(i.owner(),row.usageId(),100L,50L,10,"LATE_REVIEW_USAGE");var receipt=ledger.get(i.owner(),row.usageId());assertThat(receipt.state()).isEqualTo("REPORTED");assertThat(receipt.reason()).isEqualTo("LATE_REVIEW_USAGE");
    }
    @Test void inFlightDuplicateDoesNotContactProviderOrReserveTwice()throws Exception{
        var i=ready();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        onCall.set(()->{entered.countDown();try{if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("Fixture timeout");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}});
        try(var pool=Executors.newSingleThreadExecutor()){
            var first=pool.submit(()->gateway.generate(i.lease(),i.price()));
            try{assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(com.fragpicker.usage.UsageAdmissionFailure.class);}
            finally{release.countDown();}
            first.get(10,TimeUnit.SECONDS);
        }
        assertThat(calls.get()).isOne();assertThat(usageCount(i.owner())).isOne();
    }
    @Test void cancellationAfterAdmissionDoesNotResurrectJobOrHideRealUsage(){
        var i=ready();onCall.set(()->{var current=jobs.get(i.owner(),i.job().id());queue.cancel(i.owner(),i.job().id(),current.revision());});
        assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(IllegalStateException.class);
        var row=jobs.get(i.owner(),i.job().id());assertThat(row.state()).isEqualTo("CANCELLED");assertThat(row.responseText()).isNull();assertThat(ledger.get(i.owner(),row.usageId()).state()).isEqualTo("REPORTED");assertThat(calls.get()).isOne();
    }
    @Test void corruptedSnapshotNeverReachesProvider(){
        var i=ready();jdbc.update("UPDATE review_generation_jobs SET input_json=JSON_SET(input_json,'$.sources[0].text','不属于已确认原文') WHERE id=?",i.job().id());
        assertThatThrownBy(()->gateway.generate(i.lease(),i.price())).isInstanceOf(IllegalStateException.class);assertThat(calls.get()).isZero();assertThat(usageCount(i.owner())).isZero();
    }
    Input pending(){var i=ready();jdbc.update("UPDATE review_generation_jobs SET lease_expires_at='2000-01-01' WHERE id=?",i.job().id());return i;}
    @Test void executorPublishesOnlyDraftsAndNeverCreatesCards(){
        var i=pending();assertThat(executor.runOnce()).isTrue();var row=jobs.get(i.owner(),i.job().id());
        assertThat(row.state()).isEqualTo("SUCCEEDED");assertThat(row.leaseToken()).isNull();assertThat(row.callState()).isEqualTo("RESPONSE_SAVED");assertThat(calls.get()).isOne();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_cards WHERE user_id=?",Integer.class,i.owner())).isZero();assertThat(executor.runOnce()).isFalse();
    }
    @Test void executorBudgetWaitDoesNotCallAndRechecksWhenDue(){
        var i=pending();var b=ledger.budget(i.owner());ledger.update(i.owner(),new com.fragpicker.usage.UsageLedgerService.Change(0L,true,0,null,b.currentQuote().fingerprint(),false));
        assertThat(executor.runOnce()).isTrue();assertThat(jobs.get(i.owner(),i.job().id()).state()).isEqualTo("BUDGET_WAIT");assertThat(calls.get()).isZero();assertThat(usageCount(i.owner())).isZero();assertThat(executor.runOnce()).isFalse();
        b=ledger.budget(i.owner());ledger.update(i.owner(),new com.fragpicker.usage.UsageLedgerService.Change(b.policy().revision(),true,2,null,b.currentQuote().fingerprint(),false));
        jdbc.update("UPDATE review_generation_jobs SET due_at='2000-01-01' WHERE id=?",i.job().id());assertThat(executor.runOnce()).isTrue();assertThat(jobs.get(i.owner(),i.job().id()).state()).isEqualTo("SUCCEEDED");assertThat(calls.get()).isOne();
    }
    @Test void executorUnknownOutcomeNeverRetriesProvider(){
        var i=pending();status.set(500);assertThat(executor.runOnce()).isTrue();assertThat(jobs.get(i.owner(),i.job().id()).state()).isEqualTo("UNKNOWN");assertThat(calls.get()).isOne();assertThat(executor.runOnce()).isFalse();assertThat(calls.get()).isOne();
    }
    @Test void executorRejectsSourceChangedDuringRequestButStillSettlesUsage(){
        var i=pending();onCall.set(()->jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",i.job().fragmentId()));
        assertThat(executor.runOnce()).isTrue();var row=jobs.get(i.owner(),i.job().id());assertThat(row.state()).isEqualTo("FAILED");assertThat(row.errorCode()).isEqualTo("REVIEW_INPUT_CHANGED");assertThat(ledger.get(i.owner(),row.usageId()).state()).isEqualTo("REPORTED");assertThat(calls.get()).isOne();
    }
    @Test void executorCancellationDuringRequestWins(){
        var i=pending();onCall.set(()->{var row=jobs.get(i.owner(),i.job().id());queue.cancel(i.owner(),row.id(),row.revision());});assertThat(executor.runOnce()).isTrue();assertThat(jobs.get(i.owner(),i.job().id()).state()).isEqualTo("CANCELLED");assertThat(calls.get()).isOne();assertThat(executor.runOnce()).isFalse();
    }
    @Test void savedResponseRecoversLocallyEvenWhenPricingChanges(){
        var i=ready();gateway.generate(i.lease(),i.price());jdbc.update("UPDATE review_generation_jobs SET lease_expires_at='2000-01-01',pricing_hash=? WHERE id=?","a".repeat(64),i.job().id());
        assertThat(executor.runOnce()).isTrue();assertThat(jobs.get(i.owner(),i.job().id()).state()).isEqualTo("SUCCEEDED");assertThat(calls.get()).isOne();assertThat(usageCount(i.owner())).isOne();
    }
    @Test void invalidSavedResponseFailsWithoutAnotherCallAndOldLeaseCannotPublish(){
        var i=ready();gateway.generate(i.lease(),i.price());jdbc.update("UPDATE review_generation_jobs SET response_text='invalid',lease_expires_at='2000-01-01' WHERE id=?",i.job().id());
        assertThat(queue.complete(i.lease())).isFalse();assertThat(executor.runOnce()).isTrue();assertThat(jobs.get(i.owner(),i.job().id()).state()).isEqualTo("FAILED");assertThat(calls.get()).isOne();assertThat(executor.runOnce()).isFalse();
    }

    @Test void executorValidatesNonemptyDraftAgainstCurrentServerEvidence(){
        var i=pending();draftPayload="""
            {"items":[{"kind":"QUESTION_ANSWER","question":"如何安排复习？","answer":"根据回忆表现安排。","options":[],"correctIndex":null,"code":null,"sourceIndex":0,"quote":"间隔重复需要根据回忆表现安排下一次复习。"}]}
            """;
        assertThat(executor.runOnce()).isTrue();assertThat(jobs.get(i.owner(),i.job().id()).state()).isEqualTo("SUCCEEDED");assertThat(calls.get()).isOne();
    }
    @Test void executorInvalidProviderResponseIsTerminalAndStillMetered(){
        var i=pending();draftPayload="not json";assertThat(executor.runOnce()).isTrue();var row=jobs.get(i.owner(),i.job().id());assertThat(row.state()).isEqualTo("FAILED");assertThat(row.callState()).isEqualTo("RESPONSE_SAVED");assertThat(ledger.get(i.owner(),row.usageId()).state()).isEqualTo("REPORTED");assertThat(executor.runOnce()).isFalse();assertThat(calls.get()).isOne();
    }

}

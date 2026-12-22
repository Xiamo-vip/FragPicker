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
class FeynmanGenerationQueueIntegrationTest {
    private static final String SCHEMA="fragpicker_review_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="间隔重复需要根据回忆表现安排下一次复习。";
    @Autowired FeynmanPreviewService feynman;
    @Autowired FeynmanGenerationQueue queue;
    @Autowired FeynmanGenerationMapper jobs;
    @Autowired com.fragpicker.usage.UsageLedgerService usage;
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
        r.add("fragpicker.integrations.chat.enabled",()->false);r.add("fragpicker.knowledge.index.enabled",()->false);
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

    FeynmanGenerationQueue.Confirmation confirmation(long owner,long segment){return confirmation(owner,segment,"我的理解：根据回忆表现安排复习。");}
    FeynmanGenerationQueue.Confirmation confirmation(long owner,long segment,String text){var p=feynman.preview(owner,segment,text);return new FeynmanGenerationQueue.Confirmation(segment,text,p.inputFingerprint(),usage.budget(owner).currentQuote().fingerprint(),true);}
    FeynmanGenerationMapper.Row submit(long owner,long segment){return queue.enqueue(owner,UUID.randomUUID().toString(),confirmation(owner,segment));}
    void expire(long id){jdbc.update("UPDATE feynman_generation_jobs SET lease_expires_at='2000-01-01' WHERE id=?",id);}
    void response(long id,String output){jdbc.update("UPDATE feynman_generation_jobs SET call_state='RESPONSE_SAVED',response_text=?,revision=revision+1 WHERE id=?",output,id);}
    final String EMPTY="{\"covered\":[],\"missing\":[],\"needsChecking\":[]}";
    void noLearningOrUsage(long owner){for(String table:List.of("review_cards","review_events","review_states","model_usage","review_generation_jobs"))assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE user_id=?",Integer.class,owner)).as(table).isZero();}

    @Test void explicitConsentFreezesExactExplanationAndIdempotentReplayCannotSubstituteText(){
        long owner=owner();var source=source(owner,TEXT);var c=confirmation(owner,source.id());String key=UUID.randomUUID().toString();var a=queue.enqueue(owner,key,c);
        assertThat(a.state()).isEqualTo("PENDING");assertThat(a.callState()).isEqualTo("NOT_STARTED");assertThat(a.inputJson()).contains(c.learnerText(),TEXT);assertThat(a.toString()+c).doesNotContain(c.learnerText(),TEXT);
        assertThat(queue.enqueue(owner,key.toUpperCase(Locale.ROOT),c).id()).isEqualTo(a.id());assertThat(jobs.active(owner)).isOne();
        code(()->queue.enqueue(owner,key,new FeynmanGenerationQueue.Confirmation(source.id(),c.learnerText()+"不同",c.inputFingerprint(),c.pricingFingerprint(),true)),HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT");
        code(()->queue.enqueue(owner,key,new FeynmanGenerationQueue.Confirmation(source.id(),c.learnerText(),"a".repeat(64),c.pricingFingerprint(),true)),HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT");
        // A replay retrieves the original receipt even if evidence has since changed, never a new job.
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变更') WHERE fragment_id=?",source.fragmentId());assertThat(queue.enqueue(owner,key,c).id()).isEqualTo(a.id());noLearningOrUsage(owner);
    }
    @Test void concurrentSameUuidCreatesOneTask()throws Exception{
        long owner=owner();var c=confirmation(owner,source(owner,TEXT).id());String key=UUID.randomUUID().toString();var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){var a=pool.submit(()->{gate.await();return queue.enqueue(owner,key,c);});var b=pool.submit(()->{gate.await();return queue.enqueue(owner,key,c);});gate.countDown();assertThat(a.get(10,TimeUnit.SECONDS).id()).isEqualTo(b.get(10,TimeUnit.SECONDS).id());}
        assertThat(jobs.active(owner)).isOne();noLearningOrUsage(owner);
    }
    @Test void concurrentDifferentRequestsCannotExceedPerOwnerQueueLimit()throws Exception{
        long owner=owner();var c=confirmation(owner,source(owner,TEXT).id());var gate=new CountDownLatch(1);var work=new ArrayList<Future<Boolean>>();
        try(var pool=Executors.newFixedThreadPool(5)){
            for(int i=0;i<5;i++)work.add(pool.submit(()->{gate.await();try{queue.enqueue(owner,UUID.randomUUID().toString(),c);return true;}catch(ApiException e){assertThat(e.code()).isEqualTo("FEYNMAN_QUEUE_FULL");return false;}}));
            gate.countDown();int count=0;for(var item:work)if(item.get(10,TimeUnit.SECONDS))count++;assertThat(count).isEqualTo(3);
        }
        assertThat(jobs.active(owner)).isEqualTo(3);noLearningOrUsage(owner);
    }
    @Test void missingConsentInvalidUuidTextAndChangedPriceCannotEnqueue(){
        long owner=owner();var s=source(owner,TEXT);var c=confirmation(owner,s.id());
        code(()->queue.enqueue(owner,UUID.randomUUID().toString(),new FeynmanGenerationQueue.Confirmation(s.id(),c.learnerText(),c.inputFingerprint(),c.pricingFingerprint(),false)),HttpStatus.BAD_REQUEST,"FEYNMAN_CONFIRMATION_REQUIRED");
        code(()->queue.enqueue(owner,"not-a-uuid",c),HttpStatus.BAD_REQUEST,"INVALID_IDEMPOTENCY_KEY");
        code(()->queue.enqueue(owner,UUID.randomUUID().toString(),new FeynmanGenerationQueue.Confirmation(s.id()," ",c.inputFingerprint(),c.pricingFingerprint(),true)),HttpStatus.BAD_REQUEST,"INVALID_FEYNMAN_EXPLANATION");
        code(()->queue.enqueue(owner,UUID.randomUUID().toString(),new FeynmanGenerationQueue.Confirmation(s.id(),c.learnerText(),"BAD",c.pricingFingerprint(),true)),HttpStatus.BAD_REQUEST,"INVALID_FEYNMAN_CONFIRMATION");
        code(()->queue.enqueue(owner,UUID.randomUUID().toString(),new FeynmanGenerationQueue.Confirmation(s.id(),c.learnerText(),c.inputFingerprint(),"a".repeat(64),true)),HttpStatus.CONFLICT,"MODEL_PRICING_CHANGED");assertThat(jobs.active(owner)).isZero();noLearningOrUsage(owner);
    }
    @Test void changedSourceCannotSubmitOrClaimAndExpiredPriceCannotStart(){
        long owner=owner();var s=source(owner,TEXT);var c=confirmation(owner,s.id());var a=queue.enqueue(owner,UUID.randomUUID().toString(),c);
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'条件变化') WHERE fragment_id=?",s.fragmentId());code(()->queue.enqueue(owner,UUID.randomUUID().toString(),c),HttpStatus.CONFLICT,"FEYNMAN_PREVIEW_CHANGED");
        assertThat(queue.claim()).isEmpty();assertThat(queue.get(owner,a.id()).errorCode()).isEqualTo("FEYNMAN_INPUT_CHANGED");
        var b=submit(owner,s.id());jdbc.update("UPDATE feynman_generation_jobs SET pricing_hash=REPEAT('a',64) WHERE id=?",b.id());assertThat(queue.claim()).isEmpty();assertThat(queue.get(owner,b.id()).errorCode()).isEqualTo("MODEL_PRICING_CHANGED");noLearningOrUsage(owner);
    }
    @Test void modifiedSnapshotIdentityTextOrProtocolFailsBeforeAnyCall(){
        long owner=owner();var s=source(owner,TEXT);
        for(String field:List.of("owner","learnerText","version","selectionVersion","extra")){
            var job=submit(owner,s.id());jdbc.update("UPDATE feynman_generation_jobs SET input_json=JSON_SET(input_json,?,?) WHERE id=?","$."+field,field.equals("owner")?"999999":"tampered",job.id());
            assertThat(queue.claim()).isEmpty();assertThat(queue.get(owner,job.id()).state()).isEqualTo("FAILED");assertThat(queue.get(owner,job.id()).errorCode()).isEqualTo("FEYNMAN_SNAPSHOT_INVALID");
        }
        noLearningOrUsage(owner);
    }
    @Test void onlyUnstartedExpiredLeaseCanBeReclaimedAndOldTokenCannotFinish(){
        long owner=owner();var a=submit(owner,source(owner,TEXT).id());var first=queue.claim().orElseThrow();assertThat(queue.claim()).isEmpty();
        assertThat(first.toString()).doesNotContain(first.token());expire(a.id());var second=queue.claim().orElseThrow();assertThat(second.token()).isNotEqualTo(first.token());
        queue.failed(first,null,null);assertThat(queue.get(owner,a.id()).state()).isEqualTo("RUNNING");assertThat(queue.complete(first)).isFalse();
        assertThatThrownBy(()->queue.complete(second)).isInstanceOf(IllegalStateException.class);noLearningOrUsage(owner);
    }
    @Test void startedOutcomeIsUnknownOnExpiryOrFailureAndNeverAutomaticallyRetried(){
        long owner=owner();var a=submit(owner,source(owner,TEXT).id());queue.claim().orElseThrow();
        // Persistence fixture for a future admitted-call fence, not actual paid I/O or billing proof.
        jdbc.update("UPDATE feynman_generation_jobs SET call_state='STARTED' WHERE id=?",a.id());expire(a.id());assertThat(queue.claim()).isEmpty();assertThat(queue.get(owner,a.id()).state()).isEqualTo("UNKNOWN");assertThat(queue.claim()).isEmpty();
        var b=submit(owner,source(owner,TEXT).id());var lease=queue.claim().orElseThrow();jdbc.update("UPDATE feynman_generation_jobs SET call_state='STARTED' WHERE id=?",b.id());queue.failed(lease,"AI_BUDGET_CALL_LIMIT",jobs.now().plusDays(1));assertThat(queue.get(owner,b.id()).state()).isEqualTo("UNKNOWN");assertThat(queue.claim()).isEmpty();noLearningOrUsage(owner);
    }
    @Test void savedResponseIsResumedWithoutRegenerationAndEmptyFeedbackIsNotLearningCompletion(){
        long owner=owner();var a=submit(owner,source(owner,TEXT).id());var first=queue.claim().orElseThrow();response(a.id(),EMPTY);expire(a.id());
        // Already saved responses are local recovery, independent of a subsequently changed quote.
        jdbc.update("UPDATE feynman_generation_jobs SET pricing_hash=REPEAT('a',64) WHERE id=?",a.id());var second=queue.claim().orElseThrow();assertThat(second.responseSaved()).isTrue();assertThat(queue.complete(first)).isFalse();assertThat(queue.complete(second)).isTrue();
        assertThat(queue.get(owner,a.id()).state()).isEqualTo("SUCCEEDED");assertThat(queue.complete(second)).isFalse();assertThat(queue.claim()).isEmpty();noLearningOrUsage(owner);
    }
    @Test void invalidResponseFailsWithNoModelRetry(){
        long owner=owner();var a=submit(owner,source(owner,TEXT).id());var lease=queue.claim().orElseThrow();response(a.id(),"{\"score\":100}");
        assertThat(queue.complete(lease)).isFalse();assertThat(queue.get(owner,a.id()).errorCode()).isEqualTo("FEYNMAN_RESPONSE_INVALID");assertThat(queue.claim()).isEmpty();noLearningOrUsage(owner);
    }
    @Test void sourceChangesDuringCallPreventPublishingEvenAStoredResponse(){
        long owner=owner();var s=source(owner,TEXT);var a=submit(owner,s.id());var lease=queue.claim().orElseThrow();response(a.id(),EMPTY);
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",s.fragmentId());assertThat(queue.complete(lease)).isFalse();assertThat(queue.get(owner,a.id()).errorCode()).isEqualTo("FEYNMAN_INPUT_CHANGED");noLearningOrUsage(owner);
    }
    @Test void cancellationRequiresCurrentRevisionAndLateWorkersCannotResurrectIt(){
        long owner=owner();var a=submit(owner,source(owner,TEXT).id());var lease=queue.claim().orElseThrow();
        code(()->queue.cancel(owner,a.id(),a.revision()),HttpStatus.CONFLICT,"FEYNMAN_JOB_CHANGED");code(()->queue.cancel(owner,a.id(),0),HttpStatus.BAD_REQUEST,"INVALID_FEYNMAN_JOB_REVISION");
        response(a.id(),EMPTY);var current=queue.get(owner,a.id());queue.cancel(owner,a.id(),current.revision());queue.cancel(owner,a.id(),current.revision());assertThat(queue.complete(lease)).isFalse();queue.failed(lease,null,null);assertThat(queue.get(owner,a.id()).state()).isEqualTo("CANCELLED");assertThat(queue.claim()).isEmpty();noLearningOrUsage(owner);
    }
    @Test void budgetWaitDefersOnlyUnstartedWorkAndRechecksSourceOnWake(){
        long owner=owner();var s=source(owner,TEXT);var a=submit(owner,s.id());var first=queue.claim().orElseThrow();
        assertThatThrownBy(()->queue.failed(first,"AI_BUDGET_CALL_LIMIT",null)).isInstanceOf(IllegalArgumentException.class);
        queue.failed(first,"AI_BUDGET_CALL_LIMIT",jobs.now().plusDays(1));assertThat(queue.get(owner,a.id()).state()).isEqualTo("BUDGET_WAIT");assertThat(queue.claim()).isEmpty();
        jdbc.update("UPDATE feynman_generation_jobs SET due_at='2000-01-01' WHERE id=?",a.id());var resumed=queue.claim().orElseThrow();assertThat(resumed.token()).isNotEqualTo(first.token());queue.failed(resumed,null,null);assertThat(queue.get(owner,a.id()).state()).isEqualTo("FAILED");
        var b=submit(owner,s.id());var waiting=queue.claim().orElseThrow();queue.failed(waiting,"AI_BUDGET_COST_LIMIT",jobs.now().plusDays(1));
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'新条件') WHERE fragment_id=?",s.fragmentId());jdbc.update("UPDATE feynman_generation_jobs SET due_at='2000-01-01' WHERE id=?",b.id());assertThat(queue.claim()).isEmpty();assertThat(queue.get(owner,b.id()).errorCode()).isEqualTo("FEYNMAN_INPUT_CHANGED");noLearningOrUsage(owner);
    }
    @Test void ownerIsolationAndSourceVideoAccountDeletesCascadeSensitiveSnapshots(){
        long owner=owner(),other=owner();var s=source(owner,TEXT);var c=confirmation(owner,s.id());var a=queue.enqueue(owner,UUID.randomUUID().toString(),c);
        code(()->queue.get(other,a.id()),HttpStatus.NOT_FOUND,"FEYNMAN_JOB_UNAVAILABLE");code(()->queue.cancel(other,a.id(),1),HttpStatus.NOT_FOUND,"FEYNMAN_JOB_UNAVAILABLE");code(()->queue.enqueue(other,UUID.randomUUID().toString(),c),HttpStatus.NOT_FOUND,"FEYNMAN_SEGMENT_UNAVAILABLE");
        segments.remove(owner,s.id());assertThat(jobs.get(owner,a.id())).isNull();
        var video=source(owner,TEXT);var b=submit(owner,video.id());jdbc.update("DELETE FROM fragments WHERE id=? AND user_id=?",video.fragmentId(),owner);assertThat(jobs.get(owner,b.id())).isNull();
        var account=submit(owner,source(owner,TEXT).id());jdbc.update("DELETE FROM users WHERE id=?",owner);assertThat(jobs.get(owner,account.id())).isNull();
    }
    @Test void disabledOwnersCannotEnqueueOrKeepBlockingFollowingOwners(){
        long first=owner(),second=owner();var s=source(first,TEXT);var c=confirmation(first,s.id());var a=queue.enqueue(first,UUID.randomUUID().toString(),c);var b=submit(second,source(second,TEXT).id());
        jdbc.update("UPDATE users SET enabled=FALSE WHERE id=?",first);code(()->queue.enqueue(first,UUID.randomUUID().toString(),c),HttpStatus.UNAUTHORIZED,"SESSION_INVALID");assertThat(queue.claim()).isEmpty();assertThat(queue.get(first,a.id()).state()).isEqualTo("CANCELLED");assertThat(queue.claim().orElseThrow().id()).isEqualTo(b.id());noLearningOrUsage(first);noLearningOrUsage(second);
    }
    @Test void databaseConstraintsRejectCrossOwnerAndImpossibleLeaseResponseStates(){
        long owner=owner(),other=owner();var a=submit(owner,source(owner,TEXT).id());
        for(String sql:List.of("UPDATE feynman_generation_jobs SET user_id="+other+" WHERE id=?","UPDATE feynman_generation_jobs SET state='RUNNING' WHERE id=?","UPDATE feynman_generation_jobs SET response_text='secret' WHERE id=?","UPDATE feynman_generation_jobs SET input_json=JSON_ARRAY() WHERE id=?","UPDATE feynman_generation_jobs SET revision=0 WHERE id=?"))
            assertThatThrownBy(()->jdbc.update(sql,a.id())).isInstanceOfSatisfying(org.springframework.dao.DataAccessException.class,e->{
                assertThat(e.getMostSpecificCause()).isInstanceOf(java.sql.SQLException.class);
                assertThat(((java.sql.SQLException)e.getMostSpecificCause()).getErrorCode()).isEqualTo(sql.contains("user_id")?1452:3819);
            });
        assertThat(queue.get(owner,a.id()).state()).isEqualTo("PENDING");noLearningOrUsage(owner);
    }
    @Test void concurrentClaimsNeverReturnTwoLiveLeasesForOneTask()throws Exception{
        long owner=owner();var a=submit(owner,source(owner,TEXT).id());var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){var one=pool.submit(()->{gate.await();return queue.claim();});var two=pool.submit(()->{gate.await();return queue.claim();});gate.countDown();var x=one.get(10,TimeUnit.SECONDS);var y=two.get(10,TimeUnit.SECONDS);assertThat((x.isPresent()?1:0)+(y.isPresent()?1:0)).isOne();assertThat(x.orElseGet(y::orElseThrow).id()).isEqualTo(a.id());}
        noLearningOrUsage(owner);
    }
}

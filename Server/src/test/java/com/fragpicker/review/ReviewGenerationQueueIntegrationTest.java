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
class ReviewGenerationQueueIntegrationTest {
    private static final String SCHEMA="fragpicker_review_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="间隔重复需要根据回忆表现安排下一次复习。";
    @Autowired ReviewCardService cards;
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
    ReviewCardService.Create draft(long segment){return new ReviewCardService.Create(segment,UUID.randomUUID().toString(),"怎样安排复习？","根据回忆表现安排。");}
    ReviewCardService.Card create(long owner,long segment){return cards.create(owner,draft(segment)).detail().card();}
    void code(Runnable work,HttpStatus status,String code){assertThatThrownBy(work::run).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.status()).isEqualTo(status);assertThat(e.code()).isEqualTo(code);});}

    ReviewGenerationQueue.Confirmation confirmation(long owner,long segment){var p=previews.preview(owner,segment);return new ReviewGenerationQueue.Confirmation(segment,p.inputFingerprint(),p.budget().currentQuote().fingerprint(),true);}
    @Test void confirmedInputIsFrozenAndDuplicateRequestDoesNotEnqueueTwice(){
        long owner=owner();var source=source(owner,TEXT);var c=confirmation(owner,source.id());String key=UUID.randomUUID().toString();
        var job=queue.enqueue(owner,key,c);assertThat(job.state()).isEqualTo("PENDING");assertThat(job.callState()).isEqualTo("NOT_STARTED");assertThat(job.inputJson()).contains(TEXT);assertThat(job.toString()).doesNotContain(TEXT);
        assertThat(queue.enqueue(owner,key,c).id()).isEqualTo(job.id());assertThat(jobs.active(owner)).isOne();
        code(()->queue.enqueue(owner,key,new ReviewGenerationQueue.Confirmation(source.id(),"a".repeat(64),c.pricingFingerprint(),true)),HttpStatus.CONFLICT,"IDEMPOTENCY_CONFLICT");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE user_id=?",Integer.class,owner)).isZero();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_cards WHERE user_id=?",Integer.class,owner)).isZero();
    }
    @Test void concurrentSameRequestIsOneDurableTask()throws Exception{
        long owner=owner();var c=confirmation(owner,source(owner,TEXT).id());String key=UUID.randomUUID().toString();var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){var a=pool.submit(()->{gate.await();return queue.enqueue(owner,key,c);});var b=pool.submit(()->{gate.await();return queue.enqueue(owner,key,c);});gate.countDown();assertThat(a.get(10,TimeUnit.SECONDS).id()).isEqualTo(b.get(10,TimeUnit.SECONDS).id());}
        assertThat(jobs.active(owner)).isOne();
    }
    @Test void staleSourceOrPriceAndMissingConfirmationCannotQueue(){
        long owner=owner();var s=source(owner,TEXT);var c=confirmation(owner,s.id());
        code(()->queue.enqueue(owner,UUID.randomUUID().toString(),new ReviewGenerationQueue.Confirmation(s.id(),c.inputFingerprint(),c.pricingFingerprint(),false)),HttpStatus.BAD_REQUEST,"REVIEW_CONFIRMATION_REQUIRED");
        code(()->queue.enqueue(owner,UUID.randomUUID().toString(),new ReviewGenerationQueue.Confirmation(s.id(),c.inputFingerprint(),"a".repeat(64),true)),HttpStatus.CONFLICT,"MODEL_PRICING_CHANGED");
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",s.fragmentId());code(()->queue.enqueue(owner,UUID.randomUUID().toString(),c),HttpStatus.CONFLICT,"REVIEW_PREVIEW_CHANGED");
    }
    @Test void leaseReclaimsOnlyUnstartedWorkAndStartedExpiryBecomesUnknown(){
        long owner=owner();var c=confirmation(owner,source(owner,TEXT).id());var job=queue.enqueue(owner,UUID.randomUUID().toString(),c);
        var first=queue.claim().orElseThrow();assertThat(queue.claim()).isEmpty();
        jdbc.update("UPDATE review_generation_jobs SET lease_expires_at='2000-01-01' WHERE id=?",job.id());var second=queue.claim().orElseThrow();assertThat(second.token()).isNotEqualTo(first.token());
        // Simulated persisted call fence, not an actual model/usage admission.
        jdbc.update("UPDATE review_generation_jobs SET call_state='STARTED',lease_expires_at='2000-01-01' WHERE id=?",job.id());assertThat(queue.claim()).isEmpty();assertThat(queue.get(owner,job.id()).state()).isEqualTo("UNKNOWN");assertThat(queue.claim()).isEmpty();
    }
    @Test void sourceChangeFailsTaskAndCancellationIsRevisionProtected(){
        long owner=owner();var s=source(owner,TEXT);var job=queue.enqueue(owner,UUID.randomUUID().toString(),confirmation(owner,s.id()));
        jdbc.update("DELETE FROM fragment_sentences WHERE fragment_id=?",s.fragmentId());assertThat(queue.claim()).isEmpty();assertThat(queue.get(owner,job.id()).state()).isEqualTo("FAILED");
        var next=queue.enqueue(owner,UUID.randomUUID().toString(),confirmation(owner,source(owner,TEXT).id()));var lease=queue.claim().orElseThrow();
        code(()->queue.cancel(owner,next.id(),next.revision()),HttpStatus.CONFLICT,"REVIEW_JOB_CHANGED");var current=queue.get(owner,next.id());queue.cancel(owner,next.id(),current.revision());queue.cancel(owner,next.id(),current.revision());assertThat(queue.get(owner,next.id()).state()).isEqualTo("CANCELLED");
    }
    @Test void ownershipQueueLimitAndSourceDeleteAreEnforced(){
        long owner=owner(),other=owner();var s=source(owner,TEXT);var c=confirmation(owner,s.id());var job=queue.enqueue(owner,UUID.randomUUID().toString(),c);
        code(()->queue.get(other,job.id()),HttpStatus.NOT_FOUND,"REVIEW_JOB_UNAVAILABLE");code(()->queue.enqueue(other,UUID.randomUUID().toString(),c),HttpStatus.NOT_FOUND,"REVIEW_SEGMENT_UNAVAILABLE");
        queue.enqueue(owner,UUID.randomUUID().toString(),c);queue.enqueue(owner,UUID.randomUUID().toString(),c);code(()->queue.enqueue(owner,UUID.randomUUID().toString(),c),HttpStatus.TOO_MANY_REQUESTS,"REVIEW_QUEUE_FULL");
        segments.remove(owner,s.id());assertThat(jobs.active(owner)).isZero();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_generation_jobs WHERE user_id=?",Integer.class,owner)).isZero();
    }
    @Test void disabledOwnersCannotBlockFollowingTasks(){
        long first=owner(),second=owner();var a=queue.enqueue(first,UUID.randomUUID().toString(),confirmation(first,source(first,TEXT).id()));var b=queue.enqueue(second,UUID.randomUUID().toString(),confirmation(second,source(second,TEXT).id()));
        jdbc.update("UPDATE users SET enabled=FALSE WHERE id=?",first);assertThat(queue.claim()).isEmpty();assertThat(queue.get(first,a.id()).state()).isEqualTo("CANCELLED");assertThat(queue.claim().orElseThrow().id()).isEqualTo(b.id());
    }
}

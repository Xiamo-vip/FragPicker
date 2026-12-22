package com.fragpicker.review;

import com.fasterxml.jackson.databind.JsonNode;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.KnowledgeResultMapper;
import com.fragpicker.knowledge.segment.*;
import com.fragpicker.user.*;
import java.time.*;
import java.time.temporal.ChronoUnit;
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
class ReviewScheduleIntegrationTest {
    private static final String SCHEMA="fragpicker_schedule_"+UUID.randomUUID().toString().replace("-","");
    private static final Instant START=Instant.parse("2024-01-01T12:00:00Z");
    @Autowired ReviewScheduleService reviews;
    @Autowired ReviewCardService cards;
    @Autowired SegmentService segments;
    @Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired UserAccountMapper users;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;
    @Autowired FsrsEngine engine;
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
    long owner(){var u=new UserAccount();String n="rs_"+UUID.randomUUID().toString().substring(0,12);u.setUsername(n);u.setUsernameNormalized(n);u.setPasswordHash("fixture-placeholder");users.insert(u);owners.add(u.getId());return u.getId();}
    ReviewCardService.Card card(long owner){
        var v=submissions.submit(owner,UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID(),null));
        knowledge.insert(v.fragmentId(),owner,5000,"原摘要","[]");jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",v.fragmentId());
        var s=segments.save(owner,new SegmentService.Draft(v.fragmentId(),1000L,3000L,"知识笔记"));
        var c=cards.create(owner,new ReviewCardService.Create(s.id(),UUID.randomUUID().toString(),"问题","答案")).detail().card();
        jdbc.update("UPDATE review_cards SET created_at=?,updated_at=? WHERE id=?",LocalDateTime.ofInstant(START.minusSeconds(1),ZoneOffset.UTC),LocalDateTime.ofInstant(START.minusSeconds(1),ZoneOffset.UTC),c.id());
        return cards.get(owner,c.id()).card();
    }
    ReviewScheduleService.Submit event(ReviewCardService.Card c,String rating,Instant at){return new ReviewScheduleService.Submit(UUID.randomUUID().toString(),c.revision(),rating,at);}
    void code(Runnable r,HttpStatus status,String code){assertThatThrownBy(r::run).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.status()).isEqualTo(status);assertThat(e.code()).isEqualTo(code);});}
    @Test void newCardsAreImmediatelyDueWithoutInventedMemoryScoresOrRows(){
        long owner=owner();var c=card(owner);var state=reviews.get(owner,c.id());
        assertThat(state.state()).isEqualTo("NEW");assertThat(state.stability()).isNull();assertThat(state.difficulty()).isNull();assertThat(state.reviewCount()).isZero();
        assertThat(state.interpretation()).isEqualTo("MODEL_ESTIMATE_NOT_MASTERY");assertThat(reviews.due(owner,20,null,null,null).items()).extracting(d->d.card().id()).containsExactly(c.id());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_states WHERE user_id=?",Integer.class,owner)).isZero();
    }
    @Test void gradesPersistVersionParametersStateAndExactNextDue(){
        long owner=owner();var c=card(owner);var result=reviews.submit(owner,c.id(),event(c,"GOOD",START));
        assertThat(result.reused()).isFalse();assertThat(result.current().dueAt()).isEqualTo(START.plusSeconds(600));assertThat(result.current().reviewCount()).isOne();
        assertThat(result.current().algorithmVersion()).isEqualTo(FsrsEngine.VERSION);assertThat(result.event().rating()).isEqualTo("GOOD");assertThat(result.event().after().stability()).isEqualTo(3.2602);
        assertThat(jdbc.queryForObject("SELECT algorithm_version FROM review_events WHERE card_id=?",String.class,c.id())).isEqualTo(FsrsEngine.VERSION);
        assertThat(jdbc.queryForObject("SELECT due_at FROM review_states WHERE card_id=?",LocalDateTime.class,c.id())).isEqualTo(LocalDateTime.ofInstant(START.plusSeconds(600),ZoneOffset.UTC));
        assertThat(jdbc.queryForObject("SELECT JSON_EXTRACT(scheduler_json,'$.enableFuzzing') FROM review_states WHERE card_id=?",String.class,c.id())).isEqualTo("false");
    }
    @Test void offlineEventReplayDoesNotCountTwiceOrChangeOriginalReviewTime(){
        long owner=owner();var c=card(owner);var input=event(c,"GOOD",null);var first=reviews.submit(owner,c.id(),input);var second=reviews.submit(owner,c.id(),input);
        assertThat(second.reused()).isTrue();assertThat(second.event()).isEqualTo(first.event());assertThat(second.current()).isEqualTo(first.current());
        assertThat(second.current().reviewCount()).isOne();assertThat(reviews.history(owner,c.id(),null,20).items()).hasSize(1);
    }
    @Test void changedEventPayloadOrCardCannotReuseAnEventId(){
        long owner=owner();var c=card(owner);var e=event(c,"GOOD",START);reviews.submit(owner,c.id(),e);
        code(()->reviews.submit(owner,c.id(),new ReviewScheduleService.Submit(e.eventId(),c.revision(),"AGAIN",START)),HttpStatus.CONFLICT,"REVIEW_EVENT_CHANGED");
        var other=card(owner);code(()->reviews.submit(owner,other.id(),e),HttpStatus.CONFLICT,"REVIEW_EVENT_CHANGED");
        assertThat(reviews.get(owner,c.id()).reviewCount()).isOne();assertThat(reviews.get(owner,other.id()).reviewCount()).isZero();
    }
    @Test void concurrentSameUuidIsOneEventWhileDifferentActualReviewsBothCount()throws Exception{
        long owner=owner();var c=card(owner);var e=event(c,"GOOD",START);var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var a=pool.submit(()->{gate.await();return reviews.submit(owner,c.id(),e);});var b=pool.submit(()->{gate.await();return reviews.submit(owner,c.id(),e);});gate.countDown();
            var first=a.get(15,TimeUnit.SECONDS);var second=b.get(15,TimeUnit.SECONDS);assertThat(first.reused()).isNotEqualTo(second.reused());
        }
        assertThat(reviews.get(owner,c.id()).reviewCount()).isOne();
        reviews.submit(owner,c.id(),event(c,"GOOD",START.plusSeconds(600)));assertThat(reviews.get(owner,c.id()).reviewCount()).isEqualTo(2);
    }
    @Test void outOfOrderEventsRecomputeTheSameChronologicalSchedule(){
        long owner=owner();var c=card(owner);var early=event(c,"AGAIN",START);var middle=event(c,"GOOD",START.plusSeconds(60));var late=event(c,"EASY",START.plus(1,ChronoUnit.DAYS));
        reviews.submit(owner,c.id(),late);reviews.submit(owner,c.id(),early);var accepted=reviews.submit(owner,c.id(),middle);
        var expected=engine.initial(START.minusSeconds(1));for(var e:List.of(early,middle,late))expected=engine.review(expected,e.rating(),e.reviewedAt());
        assertThat(accepted.current().dueAt()).isEqualTo(expected.dueAt());assertThat(accepted.current().stability()).isEqualTo(expected.stability());assertThat(accepted.current().reviewCount()).isEqualTo(3);
        assertThat(reviews.history(owner,c.id(),null,20).items()).extracting(ReviewScheduleService.Event::sequenceNo).containsExactly(2,1,3);
        assertThat(reviews.submit(owner,c.id(),late).current()).isEqualTo(accepted.current());
    }
    @Test void equalMillisecondEventsHaveStableUuidOrderIndependentOfArrival(){
        long owner=owner();var c=card(owner);
        var a=new ReviewScheduleService.Submit("00000000-0000-0000-0000-000000000001",1L,"AGAIN",START);
        var b=new ReviewScheduleService.Submit("00000000-0000-0000-0000-000000000002",1L,"EASY",START);
        reviews.submit(owner,c.id(),b);var result=reviews.submit(owner,c.id(),a);
        var expected=engine.review(engine.review(engine.initial(START.minusSeconds(1)),"AGAIN",START),"EASY",START);
        assertThat(result.current().stability()).isEqualTo(expected.stability());assertThat(result.current().dueAt()).isEqualTo(expected.dueAt());
    }
    @Test void lapseAndRelearningAreCountedWithoutClaimingActualMastery(){
        long owner=owner();var c=card(owner);reviews.submit(owner,c.id(),event(c,"EASY",START));var result=reviews.submit(owner,c.id(),event(c,"AGAIN",START.plus(1,ChronoUnit.DAYS)));
        assertThat(result.current().state()).isEqualTo("RELEARNING");assertThat(result.current().lapseCount()).isOne();assertThat(result.current().dueAt()).isEqualTo(START.plus(1,ChronoUnit.DAYS).plusSeconds(600));
    }
    @Test void changingQuestionResetsCurrentCycleButRetainsVersionedHistoryAndReplayReceipt(){
        long owner=owner();var c=card(owner);var first=event(c,"GOOD",START);reviews.submit(owner,c.id(),first);
        var edit=cards.edit(owner,c.id(),new ReviewCardService.Edit(c.revision(),"新问题","新答案")).card();
        assertThat(reviews.get(owner,c.id()).state()).isEqualTo("NEW");assertThat(reviews.history(owner,c.id(),null,20).items()).hasSize(1);
        assertThat(reviews.submit(owner,c.id(),first).reused()).isTrue();assertThat(reviews.get(owner,c.id()).reviewCount()).isZero();
        code(()->reviews.submit(owner,c.id(),event(c,"GOOD",null)),HttpStatus.CONFLICT,"REVIEW_CARD_CHANGED");
        var next=reviews.submit(owner,c.id(),event(edit,"EASY",null));assertThat(next.current().reviewCount()).isOne();
        assertThat(reviews.history(owner,c.id(),null,20).items()).extracting(ReviewScheduleService.Event::cardRevision).containsExactly(2L,1L);
    }
    @Test void transactionFailureDoesNotLeaveEventOrAdvanceMemory(){
        long owner=owner();var c=card(owner);var e=event(c,"GOOD",START);
        jdbc.execute("CREATE TRIGGER reject_review_state BEFORE INSERT ON review_states FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'");
        try{assertThatThrownBy(()->reviews.submit(owner,c.id(),e)).isInstanceOf(RuntimeException.class);}finally{jdbc.execute("DROP TRIGGER reject_review_state");}
        assertThat(reviews.history(owner,c.id(),null,20).items()).isEmpty();assertThat(reviews.get(owner,c.id()).reviewCount()).isZero();
        assertThat(reviews.submit(owner,c.id(),e).reused()).isFalse();
    }
    @Test void failedLateReplayRollsBackExistingDerivedHistoryAndNewEventTogether(){
        long owner=owner();var c=card(owner);reviews.submit(owner,c.id(),event(c,"EASY",START.plus(1,ChronoUnit.DAYS)));
        var before=reviews.get(owner,c.id());var history=reviews.history(owner,c.id(),null,20);var late=event(c,"AGAIN",START);
        jdbc.execute("CREATE TRIGGER reject_review_update BEFORE UPDATE ON review_states FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'");
        try{assertThatThrownBy(()->reviews.submit(owner,c.id(),late)).isInstanceOf(RuntimeException.class);}finally{jdbc.execute("DROP TRIGGER reject_review_update");}
        assertThat(reviews.get(owner,c.id())).isEqualTo(before);assertThat(reviews.history(owner,c.id(),null,20)).isEqualTo(history);
        assertThat(reviews.submit(owner,c.id(),late).current().reviewCount()).isEqualTo(2);
    }
    @Test void compositeForeignKeysProtectSchedulingOwnersAndDisabledAccountsCannotGrade(){
        long owner=owner(),other=owner();var a=card(owner);var b=card(other);reviews.submit(owner,a.id(),event(a,"GOOD",START));
        assertThatThrownBy(()->jdbc.update("UPDATE review_states SET user_id=? WHERE card_id=?",other,a.id())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(()->jdbc.update("UPDATE review_events SET card_id=? WHERE card_id=?",b.id(),a.id())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        jdbc.update("UPDATE users SET enabled=FALSE WHERE id=?",owner);code(()->reviews.submit(owner,a.id(),event(a,"GOOD",null)),HttpStatus.UNAUTHORIZED,"SESSION_INVALID");
    }
    @Test void applicationCardIdsLargerThanIntRemainExactWhileUpstreamUsesSeparateIdentity(){
        long owner=owner();jdbc.execute("ALTER TABLE review_cards AUTO_INCREMENT=3000000000");var c=card(owner);
        assertThat(c.id()).isGreaterThan(Integer.MAX_VALUE);var result=reviews.submit(owner,c.id(),event(c,"GOOD",START));assertThat(result.event().cardId()).isEqualTo(c.id());
        assertThat(jdbc.queryForObject("SELECT JSON_EXTRACT(card_json,'$.cardId') FROM review_states WHERE card_id=?",String.class,c.id())).isEqualTo("0");
    }
    @Test void cardSegmentVideoAndAccountDeletionCleanSchedulingAndCannotReplayDeletedCards(){
        long owner=owner();var first=card(owner);var e=event(first,"GOOD",START);reviews.submit(owner,first.id(),e);cards.remove(owner,first.id(),first.revision());
        code(()->reviews.submit(owner,first.id(),e),HttpStatus.NOT_FOUND,"REVIEW_CARD_UNAVAILABLE");assertEmpty(owner);
        var c=card(owner);reviews.submit(owner,c.id(),event(c,"GOOD",START));segments.remove(owner,c.segmentId());assertEmpty(owner);
        c=card(owner);reviews.submit(owner,c.id(),event(c,"GOOD",START));jdbc.update("DELETE FROM fragments WHERE id=?",c.fragmentId());assertEmpty(owner);
        c=card(owner);reviews.submit(owner,c.id(),event(c,"GOOD",START));jdbc.update("DELETE FROM users WHERE id=?",owner);assertEmpty(owner);
    }
    void assertEmpty(long owner){for(String table:List.of("review_events","review_states"))assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE user_id=?",Integer.class,owner)).isZero();}
    @Test void futurePreCreationInvalidRatingsAndChangedAlgorithmVersionsAreRejected(){
        long owner=owner();var c=card(owner);
        for(var input:List.of(event(c,"BAD",START),event(c,"GOOD",START.minusSeconds(2)),event(c,"GOOD",Instant.now().plusSeconds(600)),new ReviewScheduleService.Submit("invalid",1L,"GOOD",START)))
            code(()->reviews.submit(owner,c.id(),input),HttpStatus.BAD_REQUEST,"INVALID_REVIEW_EVENT");
        reviews.submit(owner,c.id(),event(c,"GOOD",START));jdbc.update("UPDATE review_states SET algorithm_version='future-version' WHERE card_id=?",c.id());
        code(()->reviews.submit(owner,c.id(),event(c,"GOOD",START.plusSeconds(600))),HttpStatus.CONFLICT,"REVIEW_SCHEDULER_VERSION");
        assertThat(reviews.history(owner,c.id(),null,20).items()).hasSize(1);
    }
    @Test void dueAndHistoryPaginationAreOwnerScopedAndUseStableCursors(){
        long owner=owner(),other=owner();var a=card(owner);var b=card(owner);var c=card(owner);card(other);
        var first=reviews.due(owner,2,null,null,null);assertThat(first.items()).extracting(d->d.card().id()).containsExactly(a.id(),b.id());
        assertThat(reviews.due(owner,2,first.asOf(),first.nextAfterDue(),first.nextAfterId()).items()).extracting(d->d.card().id()).containsExactly(c.id());
        var current=reviews.submit(owner,a.id(),event(a,"GOOD",null));assertThat(reviews.due(owner,20,null,null,null).items()).extracting(d->d.card().id()).doesNotContain(a.id());
        reviews.submit(owner,a.id(),event(a,"GOOD",null));var h=reviews.history(owner,a.id(),null,1);assertThat(h.items()).hasSize(1);assertThat(reviews.history(owner,a.id(),h.nextBefore(),1).items()).hasSize(1);
        code(()->reviews.due(owner,51,null,null,null),HttpStatus.BAD_REQUEST,"INVALID_REVIEW_EVENT");
        code(()->reviews.due(owner,20,null,Instant.now(),null),HttpStatus.BAD_REQUEST,"INVALID_REVIEW_EVENT");
    }
    @Test void httpBindsIdentityGradesAllFourRatingsAndRejectsForeignOrFractionalVersions(){
        var credentials=Map.of("username","rs_http_"+UUID.randomUUID().toString().substring(0,8),"password","Integration-password-123");
        long owner=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class).getBody().path("id").asLong();owners.add(owner);
        long other=owner();var foreign=card(other);String token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();
        var h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);
        for(String rating:List.of("AGAIN","HARD","GOOD","EASY")){
            var c=card(owner);var body=new HashMap<String,Object>();body.put("eventId",UUID.randomUUID().toString());body.put("cardRevision",1);body.put("rating",rating);body.put("userId",other);
            var response=http.exchange("/api/v1/reviews/cards/"+c.id()+"/events",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");assertThat(response.getBody().path("current").path("reviewCount").asInt()).isOne();
            assertThat(http.exchange("/api/v1/reviews/cards/"+c.id()+"/events",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
            body.put("cardRevision",1.5);assertThat(http.exchange("/api/v1/reviews/cards/"+c.id()+"/events",HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        for(String path:List.of("/state","/events"))assertThat(http.exchange("/api/v1/reviews/cards/"+foreign.id()+path,HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.exchange("/api/v1/reviews/cards/"+foreign.id()+"/events",HttpMethod.POST,new HttpEntity<>(Map.of("eventId",UUID.randomUUID().toString(),"cardRevision",1,"rating","GOOD"),h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.getForEntity("/api/v1/reviews/due",JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(http.exchange("/api/v1/reviews/due",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE user_id=?",Integer.class,owner)).isZero();
    }
}

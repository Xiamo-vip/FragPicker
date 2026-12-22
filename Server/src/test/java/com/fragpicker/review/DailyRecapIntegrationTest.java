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
class DailyRecapIntegrationTest {
    private static final String SCHEMA="fragpicker_review_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="间隔重复需要根据回忆表现安排下一次复习。";
    @Autowired ReviewCardService cards;
    @Autowired DailyRecapService recap;
    @Autowired DailyRecapMapper recapData;
    @Autowired ReviewCardMapper cardData;
    @Autowired ReviewScheduleService reviews;
    @Autowired com.fragpicker.digest.DigestReadService digestRead;
    @Autowired com.fragpicker.digest.DigestStore digestStore;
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

    DailyRecapService.Recap at(long owner,java.time.Instant instant){return new DailyRecapService(recapData,cardData,cards,digestRead,users,java.time.Clock.fixed(instant,java.time.ZoneOffset.UTC)).get(owner);}
    void timestamp(long segment,String value){jdbc.update("UPDATE knowledge_segments SET created_at=?,updated_at=? WHERE id=?",value,value,segment);}
    void digest(long owner,long video,java.time.LocalDate date){
        jdbc.update("UPDATE fragments SET business_date=? WHERE id=?",date,video);
        jdbc.update("UPDATE fragment_knowledge SET enriched_summary='小结',bullet_points=JSON_ARRAY('知识'),categories=JSON_ARRAY('LEARNING'),enriched_at=UTC_TIMESTAMP(3),enrichment_model='fixture' WHERE fragment_id=?",video);
        digestStore.enqueue(owner,date,java.time.LocalDateTime.of(2000,1,1,0,0),false);var lease=digestStore.claim().orElseThrow();digestStore.snapshot(lease);
        var points=java.util.stream.IntStream.rangeClosed(1,4).mapToObj(i->new com.fragpicker.digest.DigestPoint("知识"+i,List.of(video))).toList();
        assertThat(digestStore.complete(lease,new com.fragpicker.digest.DigestPiece(owner,date,1,1,"已有摘要",points,List.of(com.fragpicker.knowledge.EnrichmentResult.Category.LEARNING),List.of("知识")))).isTrue();
    }
    long rows(String table,long owner){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE user_id=?",Long.class,owner);}
    @Test void emptyRecapIsReadOnlyAndDoesNotInventMasteryGoalsOrDuration(){
        long owner=owner();for(int i=0;i<2;i++){
            var r=recap.get(owner);assertThat(r.highlights()).isEmpty();assertThat(r.due()).isEmpty();assertThat(r.dueTotal()).isZero();assertThat(r.todayReviewEvents()).isZero();assertThat(r.historical()).isNull();assertThat(r.anniversaries()).isEmpty();assertThat(r.frequentForgetting()).isEmpty();assertThat(r.learningGoalsAvailable()).isFalse();assertThat(r.suggestedSeconds()).isEqualTo(180);assertThat(r.interpretation()).isEqualTo("GUIDANCE_NOT_TRACKED_TIME_OR_MASTERY");
        }
        for(String table:List.of("model_usage","daily_digests","review_events","review_states","review_generation_jobs"))assertThat(rows(table,owner)).as(table).isZero();
    }
    @Test void fallbackUsesBeijingDayAndNeverLabelsLatestNotesAsImportantAiKnowledge(){
        long owner=owner(),other=owner();var old=source(owner,TEXT);timestamp(old.id(),"2026-12-23 15:59:59.999");var first=source(owner,TEXT);timestamp(first.id(),"2026-12-23 16:00:00");
        var future=source(owner,TEXT);timestamp(future.id(),"2026-12-23 16:02:00");var foreign=source(other,"机密");timestamp(foreign.id(),"2026-12-23 16:00:00");
        var r=at(owner,java.time.Instant.parse("2026-12-23T16:01:00Z"));assertThat(r.date()).isEqualTo(java.time.LocalDate.of(2026,12,24));assertThat(r.highlights()).hasSize(1);assertThat(r.highlights().getFirst().sources().getFirst().segmentId()).isEqualTo(first.id());assertThat(r.highlightSelection()).isEqualTo("TODAY_SAVED_SEGMENTS_NOT_IMPORTANCE_RANKED");assertThat(r.historical().segmentId()).isEqualTo(old.id());assertThat(r.businessZone()).isEqualTo("Asia/Shanghai");assertThat(r.forgettingWindowStart()).isEqualTo(r.date().minusDays(29));
        var before=at(owner,java.time.Instant.parse("2026-12-23T15:59:59.999Z"));assertThat(before.date()).isEqualTo(java.time.LocalDate.of(2026,12,23));assertThat(before.highlights()).extracting(p->p.sources().getFirst().segmentId()).containsExactly(old.id());
    }
    @Test void validExistingDigestKeepsOnlyFirstThreeOwnedPointsWithoutGeneratingAgain(){
        long owner=owner();var source=source(owner,TEXT);var today=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai"));digest(owner,source.fragmentId(),today);
        var r=recap.get(owner);assertThat(r.highlightSelection()).isEqualTo("EXISTING_DIGEST_ORDER");assertThat(r.highlights()).extracting(DailyRecapService.Point::text).containsExactly("知识1","知识2","知识3");assertThat(r.highlights()).allSatisfy(p->{assertThat(p.sources()).singleElement().satisfies(t->{assertThat(t.fragmentId()).isEqualTo(source.fragmentId());assertThat(t.startMs()).isNull();});});
        assertThat(rows("model_usage",owner)).isZero();assertThat(rows("review_events",owner)).isZero();
    }
    @Test void unavailableDigestDoesNotHideDueReviewOrPublishPoisonedResults(){
        long owner=owner();var s=source(owner,TEXT);create(owner,s.id());digest(owner,s.fragmentId(),java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")));
        jdbc.update("UPDATE daily_digests SET result_json=JSON_SET(result_json,'$.userId',?) WHERE user_id=?",owner(),owner);
        var r=recap.get(owner);assertThat(r.digestStatus()).isEqualTo("UNAVAILABLE");assertThat(r.highlightSelection()).isEqualTo("TODAY_SAVED_SEGMENTS_NOT_IMPORTANCE_RANKED");assertThat(r.dueTotal()).isOne();assertThat(r.due()).hasSize(1);assertThat(r.highlights()).noneMatch(p->p.text().equals("知识1"));assertThat(rows("model_usage",owner)).isZero();
    }
    @Test void duplicateAndLateEventsUseReviewTimeAndFrequentForgettingUsesCurrentQuestionRevision(){
        long owner=owner();var a=create(owner,source(owner,TEXT).id());var b=create(owner,source(owner,TEXT).id());
        var event=new ReviewScheduleService.Submit(UUID.randomUUID().toString(),a.revision(),"AGAIN",null);reviews.submit(owner,a.id(),event);reviews.submit(owner,a.id(),event);
        reviews.submit(owner,a.id(),new ReviewScheduleService.Submit(UUID.randomUUID().toString(),a.revision(),"AGAIN",null));reviews.submit(owner,a.id(),new ReviewScheduleService.Submit(UUID.randomUUID().toString(),a.revision(),"GOOD",null));
        for(int i=0;i<2;i++)reviews.submit(owner,b.id(),new ReviewScheduleService.Submit(UUID.randomUUID().toString(),b.revision(),"AGAIN",null));
        var r=recap.get(owner);assertThat(r.todayReviewEvents()).isEqualTo(5);assertThat(r.todayReviewedCards()).isEqualTo(2);assertThat(r.frequentForgetting()).hasSize(2);
        cards.edit(owner,b.id(),new ReviewCardService.Edit(b.revision(),"新题目","新答案"));r=recap.get(owner);assertThat(r.todayReviewEvents()).isEqualTo(5);assertThat(r.frequentForgetting()).singleElement().satisfies(f->{assertThat(f.card().id()).isEqualTo(a.id());assertThat(f.againCount()).isEqualTo(2);assertThat(f.attempts()).isEqualTo(3);});
        var start=java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).atStartOfDay(java.time.ZoneId.of("Asia/Shanghai")).toInstant();
        jdbc.update("UPDATE review_events SET reviewed_at=? WHERE user_id=? AND card_id=? LIMIT 1",java.time.LocalDateTime.ofInstant(start.minusMillis(1),java.time.ZoneOffset.UTC),owner,b.id());
        assertThat(recap.get(owner).todayReviewEvents()).isEqualTo(4);
        jdbc.update("UPDATE review_events SET reviewed_at=? WHERE user_id=? AND card_id=?",java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).plusMinutes(4),owner,b.id());assertThat(recap.get(owner).todayReviewEvents()).isEqualTo(3);
    }
    @Test void anniversaryRespectsLeapDayAndHistoricalChoiceIsStableAndOwned(){
        long owner=owner(),other=owner();var matching=source(owner,TEXT);var nonmatching=source(owner,TEXT);var foreign=source(other,"秘密");
        for(var s:List.of(matching,nonmatching,foreign))timestamp(s.id(),"2024-01-01 00:00:00");
        jdbc.update("UPDATE fragments SET business_date='2024-02-29' WHERE id IN (?,?)",matching.fragmentId(),foreign.fragmentId());jdbc.update("UPDATE fragments SET business_date='2027-02-28' WHERE id=?",nonmatching.fragmentId());
        var now=java.time.Instant.parse("2028-02-29T04:00:00Z");var a=at(owner,now);var b=at(owner,now);assertThat(a.anniversaries()).singleElement().satisfies(s->assertThat(s.segmentId()).isEqualTo(matching.id()));assertThat(a.historical()).isEqualTo(b.historical());assertThat(a.historical().segmentId()).isIn(matching.id(),nonmatching.id());
    }
    @Test void deletionAndDuePreviewReflectActualCurrentCardsAndNoFakeCompletion(){
        long owner=owner(),other=owner();var source=source(owner,TEXT);var card=create(owner,source.id());create(other,source(other,TEXT).id());
        assertThat(recap.get(owner).dueTotal()).isOne();reviews.submit(owner,card.id(),new ReviewScheduleService.Submit(UUID.randomUUID().toString(),card.revision(),"GOOD",null));assertThat(recap.get(owner).dueTotal()).isZero();assertThat(recap.get(owner).todayReviewEvents()).isOne();
        cards.remove(owner,card.id(),card.revision());var r=recap.get(owner);assertThat(r.dueTotal()).isZero();assertThat(r.todayReviewEvents()).isZero();assertThat(r.frequentForgetting()).isEmpty();
        segments.remove(owner,source.id());assertThat(recap.get(owner).highlights()).isEmpty();
    }
    @Test void httpBindsOwnerAndReturnsNoStoreWithoutNewAiOrReviewEvents(){
        var credentials=Map.of("username","rc_"+UUID.randomUUID().toString().substring(0,8),"password","Integration-password-123");long owner=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class).getBody().path("id").asLong();owners.add(owner);create(owner,source(owner,TEXT).id());create(owner(),source(owners.getLast(),"其他人的秘密").id());
        var token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();var h=new HttpHeaders();h.setBearerAuth(token);
        var result=http.exchange("/api/v1/reviews/recap?userId="+owners.getLast(),HttpMethod.GET,new HttpEntity<>(h),JsonNode.class);assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");assertThat(result.getBody().path("dueTotal").asLong()).isOne();assertThat(result.getBody().toString()).doesNotContain("其他人的秘密");assertThat(result.getBody().path("version").asText()).isEqualTo("DAILY_RECAP_V1");assertThat(http.getForEntity("/api/v1/reviews/recap",JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);assertThat(rows("review_events",owner)).isZero();assertThat(rows("model_usage",owner)).isZero();
    }
    @Test void historicalPoolAndTodayHighlightsAreActuallyBounded(){
        long owner=owner();var first=source(owner,TEXT);timestamp(first.id(),"2020-01-01 00:00:00");
        for(int i=0;i<205;i++){var saved=segments.save(owner,new SegmentService.Draft(first.fragmentId(),(long)i+1,(long)i+2,"历史笔记"+i));timestamp(saved.id(),"2020-01-01 00:00:00");}
        var now=java.time.Instant.now();var day=now.atZone(java.time.ZoneId.of("Asia/Shanghai")).toLocalDate();var start=java.time.LocalDateTime.ofInstant(day.atStartOfDay(java.time.ZoneId.of("Asia/Shanghai")).toInstant(),java.time.ZoneOffset.UTC);
        var pool=recapData.historical(owner,start);assertThat(pool).hasSize(200);assertThat(pool).noneMatch(s->s.segmentId()==first.id());assertThat(pool).contains(at(owner,now).historical());
        for(int i=0;i<5;i++)segments.save(owner,new SegmentService.Draft(first.fragmentId(),3000L+i,3001L+i,"今天标记"+i));
        assertThat(recap.get(owner).highlights()).hasSize(3);assertThat(rows("model_usage",owner)).isZero();
    }
    @Test void dueTotalIsNotTheTruncatedThreeCardPreview(){
        long owner=owner();var source=source(owner,TEXT);for(int i=0;i<5;i++)create(owner,source.id());var r=recap.get(owner);assertThat(r.dueTotal()).isEqualTo(5);assertThat(r.due()).hasSize(3);assertThat(r.todayReviewEvents()).isZero();
        assertThat(r.due()).extracting(d->d.card().id()).doesNotHaveDuplicates();assertThat(rows("review_states",owner)).isZero();
    }

    @Test void blankNotesAndBlankMetadataHaveANeutralNonemptyFallback(){
        long owner=owner();var s=source(owner,TEXT);jdbc.update("UPDATE knowledge_segments SET note='' WHERE id=?",s.id());
        jdbc.update("UPDATE fragment_knowledge SET display_title='   ' WHERE fragment_id=?",s.fragmentId());
        jdbc.update("INSERT INTO fragment_video_metadata(fragment_id,user_id,title,video_url,parsed_at) VALUES(?,?,'   ','https://example.com/fixture.mp4',UTC_TIMESTAMP(3))",s.fragmentId(),owner);
        var r=recap.get(owner);assertThat(r.highlights()).singleElement().satisfies(p->{assertThat(p.text()).isEqualTo("已保存知识片段");assertThat(p.sources().getFirst().segmentId()).isEqualTo(s.id());});assertThat(r.highlightSelection()).isEqualTo("TODAY_SAVED_SEGMENTS_NOT_IMPORTANCE_RANKED");assertThat(rows("model_usage",owner)).isZero();
    }

}

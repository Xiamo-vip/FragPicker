package com.fragpicker.learning.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.KnowledgeResultMapper;
import com.fragpicker.knowledge.segment.SegmentService;
import com.fragpicker.knowledge.tool.HistoryToolFactory;
import com.fragpicker.learning.action.*;
import com.fragpicker.review.*;
import com.fragpicker.user.*;
import java.time.*;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class LearningProgressIntegrationTest {
    static final String SCHEMA="fragpicker_progress_"+UUID.randomUUID().toString().replace("-","");
    static final Instant NOW=Instant.parse("2024-01-31T16:00:00Z"); // Beijing February 1, exact month boundary.
    @Autowired LearningProgressMapper data;@Autowired LearningProgressToolReader reader;@Autowired GrowthFactsMapper growth;
    @Autowired HistoryToolFactory factory;@Autowired UserAccountMapper users;@Autowired JdbcTemplate jdbc;
    @Autowired SubmissionService submissions;@Autowired KnowledgeResultMapper knowledge;@Autowired SegmentService segments;
    @Autowired ReviewCardService cards;@Autowired ReviewCardMapper cardData;@Autowired ReviewScheduleMapper schedules;@Autowired FsrsEngine fsrs;
    @Autowired ActionMapper actions;@Autowired ActionSourceService actionSources;@Autowired ObjectMapper json;
    @Autowired PlatformTransactionManager transactions;
    final List<Long> owners=new ArrayList<>();
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        String original=System.getenv("DB_TEST_URL"),u=System.getenv("DB_TEST_USERNAME"),p=System.getenv("DB_TEST_PASSWORD");
        try(var c=java.sql.DriverManager.getConnection(original,u,p);var s=c.createStatement()){s.execute("CREATE DATABASE "+SCHEMA+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");}catch(java.sql.SQLException e){throw new IllegalStateException(e);}
        int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);
        r.add("spring.datasource.url",()->address.substring(0,address.lastIndexOf('/')+1)+SCHEMA+(q<0?"":original.substring(q)));
        r.add("spring.datasource.username",()->u);r.add("spring.datasource.password",()->p);
        r.add("fragpicker.integrations.chat.enabled",()->false);r.add("fragpicker.knowledge.index.enabled",()->false);
    }
    @AfterEach void cleanup(){for(long owner:owners)jdbc.update("DELETE FROM users WHERE id=?",owner);}
    @AfterAll static void drop()throws Exception {try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}}
    long owner(){var u=new UserAccount();String n="progress_"+UUID.randomUUID().toString().substring(0,12);u.setUsername(n);u.setUsernameNormalized(n);u.setPasswordHash("fixture-only");users.insert(u);owners.add(u.getId());return u.getId();}
    static String key(){return UUID.randomUUID().toString();}
    static LocalDateTime utc(Instant at){return LocalDateTime.ofInstant(at,ZoneOffset.UTC);}
    record Fixture(long owner,long video,long segment,long card){}
    Fixture fixture(long owner,Instant at) {
        long video=submissions.submit(owner,key(),new SubmissionRequest("https://b23.tv/"+key(),"private-intent")).fragmentId();
        knowledge.insert(video,owner,5000,"private-summary","[]");
        knowledge.insertSentence(video,owner,0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,0,5000,"用导数表示变化率。"));
        jdbc.update("UPDATE fragments SET status='READY',created_at=? WHERE id=?",utc(at),video);
        jdbc.update("UPDATE submission_requests SET created_at=? WHERE fragment_id=?",utc(at),video);
        long segment=segments.save(owner,new SegmentService.Draft(video,1000L,2000L,"private-note")).id();
        jdbc.update("UPDATE knowledge_segments SET created_at=? WHERE id=?",utc(at),segment);
        long card=cards.create(owner,new ReviewCardService.Create(segment,key(),"private-question","private-answer")).detail().card().id();
        jdbc.update("UPDATE review_cards SET created_at=?,updated_at=? WHERE id=?",utc(at),utc(at),card);
        return new Fixture(owner,video,segment,card);
    }
    <T>T tx(boolean fresh,Supplier<T> work) {
        var t=new TransactionTemplate(transactions);t.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
        if(fresh)t.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return t.execute(s->work.get());
    }
    void review(Fixture f,Instant at) {tx(true,()->new ReviewScheduleService(schedules,cardData,cards,users,fsrs,Clock.fixed(at,ZoneOffset.UTC))
        .submit(f.owner(),f.card(),new ReviewScheduleService.Submit(key(),1L,"GOOD",at)));}
    LearningProgressToolReader fixed() {
        return new LearningProgressToolReader(new GrowthFactsService(growth,users,Clock.fixed(NOW,ZoneOffset.UTC)),data,json);
    }
    @Test void emptyLibraryHasKnownZerosButNoMasteryOrCompletionRateEstimate() {
        var o=tx(false,()->fixed().read(owner(),"MONTH","2024-01-01"));var d=o.view().data();
        assertThat(d.periodActivity().reviewEvents()).isZero();assertThat(d.currentReviewQueue()).isEqualTo(new LearningProgressMapper.Queue(0,0,0,0,0));
        assertThat(d.collectedReviewCohort().percent()).isNull();
        assertThat(d.unavailable()).extracting(GrowthFactsService.Unavailable::metric).contains("WATCH_DURATION_MS","KNOWLEDGE_MASTERY","REVIEW_COMPLETION_RATE");
    }
    @Test void queueMatchesCurrentRevisionAndExcludesOtherAccountsDeletedAndFutureCards() {
        long owner=owner();var ungraded=fixture(owner,NOW.minusSeconds(86400));var due=fixture(owner,NOW.minusSeconds(86400));
        var later=fixture(owner,NOW.minusSeconds(86400));var edited=fixture(owner,NOW.minusSeconds(86400));
        review(due,NOW.minusSeconds(3600));review(later,NOW.minusSeconds(3600));review(edited,NOW.minusSeconds(3600));
        jdbc.update("UPDATE review_states SET due_at=? WHERE card_id=?",utc(NOW),due.card());
        jdbc.update("UPDATE review_states SET due_at=? WHERE card_id=?",utc(NOW.plusSeconds(1)),later.card());
        jdbc.update("UPDATE review_cards SET revision=2,updated_at=? WHERE id=?",utc(NOW.minusSeconds(1)),edited.card());
        var deleted=fixture(owner,NOW.minusSeconds(86400));cards.remove(owner,deleted.card(),1L);
        fixture(owner,NOW.plusSeconds(1));fixture(owner(),NOW.minusSeconds(1));
        assertThat(data.queue(owner,utc(NOW))).isEqualTo(new LearningProgressMapper.Queue(4,3,2,1,1));
        assertThat(schedules.due(owner,utc(NOW),null,null,100)).extracting(ReviewScheduleMapper.DueKey::id)
            .containsExactlyInAnyOrder(ungraded.card(),due.card(),edited.card());
    }
    @Test void januaryActivityAndCurrentQueueKeepDifferentTimeScopesAcrossBeijingBoundary() {
        var f=fixture(owner(),NOW.minusSeconds(60));review(f,NOW.minusSeconds(30));
        tx(true,()->{
            var service=new ActionService(actions,actionSources,users,Clock.fixed(NOW.minusSeconds(25),ZoneOffset.UTC));
            long a=service.create(f.owner(),new ActionCommands.Create(key(),f.segment(),actionSources.preview(f.owner(),f.segment()).inputFingerprint(),"private-action","private-description",null,true)).detail().action().id();
            service.complete(f.owner(),a,new ActionCommands.Completion(key(),1L,true,"private-result",true));return null;
        });
        var january=tx(false,()->fixed().read(f.owner(),"MONTH","2024-01-01")).view();
        var february=tx(false,()->fixed().read(f.owner(),"MONTH","2024-02-01")).view();
        assertThat(january.provisional()).isFalse();assertThat(february.provisional()).isTrue();
        assertThat(january.data().periodActivity().reviewEvents()).isOne();assertThat(january.data().periodActivity().practiceCompletions()).isOne();
        assertThat(february.data().periodActivity().reviewEvents()).isZero();assertThat(february.data().periodActivity().practiceCompletions()).isZero();
        assertThat(january.data().currentReviewQueue()).isEqualTo(february.data().currentReviewQueue());
        assertThat(january.queueScope()).contains("NOT_HISTORICAL_PERIOD_QUEUE");
    }
    @Test void realFactoryWorksWithoutReportOrModelAndLeavesBusinessTablesUnchanged()throws Exception {
        var f=fixture(owner(),NOW.minusSeconds(1));var before=snapshot(f.owner());
        var tool=factory.bind(new CurrentUser(f.owner()));String raw=tool.getLearningProgress("MONTH","2024-01-01");tool.ensureLearningProgressCurrent();
        var n=json.readTree(raw);assertThat(n.path("status").asText()).isEqualTo("CURRENT");
        assertThat(n.path("data").path("periodActivity").path("collectedVideos").asLong()).isOne();
        assertThat(raw).doesNotContain("private-","fingerprint","userId","cardId","fragmentId","[资料");
        assertThat(tool.cards()).isEmpty();assertThat(snapshot(f.owner())).isEqualTo(before);
    }
    Map<String,String> snapshot(long owner) {
        var result=new TreeMap<String,String>();for(String table:List.of("review_cards","review_states","review_events","action_items","learning_events","periodic_reports","model_usage","review_generation_jobs"))
            result.put(table,jdbc.queryForList("SELECT * FROM "+table+" WHERE user_id=? ORDER BY "+("review_states".equals(table)?"card_id":"id"),owner).toString());
        return result;
    }
    @Test void freshFinalizationSeesDeletionEvenInsideOlderRepeatableReadTransaction() {
        var f=fixture(owner(),NOW.minusSeconds(1));var observed=reader.read(f.owner(),"MONTH","2024-01-01");
        tx(false,()->{
            assertThat(data.queue(f.owner(),utc(Instant.now())).activeCards()).isOne();
            tx(true,()->{cards.remove(f.owner(),f.card(),1L);return null;});
            assertThat(data.queue(f.owner(),utc(Instant.now())).activeCards()).isOne(); // outer snapshot is deliberately stale.
            assertThat(reader.current(f.owner(),observed.proof())).isFalse();return null;
        });
    }
    @Test void disabledAccountAndFuturePeriodAreRejectedInsteadOfZeroData() {
        long owner=owner();jdbc.update("UPDATE users SET enabled=FALSE WHERE id=?",owner);
        assertThatThrownBy(()->reader.read(owner,"MONTH","2024-01-01")).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("SESSION_INVALID"));
        long active=owner();assertThatThrownBy(()->reader.read(active,"MONTH","9998-01-01")).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("INVALID_REPORT_PERIOD"));
    }
}

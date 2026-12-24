package com.fragpicker.learning.report;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.KnowledgeResultMapper;
import com.fragpicker.knowledge.segment.*;
import com.fragpicker.review.*;
import com.fragpicker.user.*;
import java.lang.annotation.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.context.annotation.*;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;

// JUnit's environment condition alone is not inherited by the concrete test classes.
@Inherited
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.TYPE)
@EnabledIfEnvironmentVariable(named = "DB_TEST_URL", matches = ".+")
@interface RequiresReportDatabase {}

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@RequiresReportDatabase
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
@Import(PeriodicReportFixture.TimeConfiguration.class)
abstract class PeriodicReportFixture {
    static final String SCHEMA="fragpicker_reports_"+UUID.randomUUID().toString().replace("-","");
    static final LocalDate JAN=LocalDate.of(2024,1,1);
    @Autowired PeriodicReportService reports;@Autowired PeriodicReportQueue queue;@Autowired PeriodicReportMapper data;
    @Autowired PeriodicReportExecutor executor;@Autowired PeriodicReportScheduler scheduler;@Autowired GrowthFactsService facts;
    @Autowired ReportSnapshot codec;@Autowired UserAccountMapper users;@Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;@Autowired SegmentService segments;@Autowired ReviewCardService cards;
    @Autowired ReviewScheduleService reviews;@Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired TestRestTemplate http;
    @Autowired ReportTime time;@Autowired PeriodicReportSettings settings;
    final List<Long> owners=new ArrayList<>();
    static class ReportTime extends Clock {
        private final AtomicReference<Instant> value=new AtomicReference<>(Instant.now());private volatile boolean ticking;private volatile long nanos;
        void set(Instant t){ticking=false;value.set(t);}
        void advance(Duration d){set(instant().plus(d));}
        void tick(Instant t){value.set(t);nanos=System.nanoTime();ticking=true;}
        @Override public ZoneId getZone(){return ZoneOffset.UTC;}
        @Override public Clock withZone(ZoneId z){return Clock.fixed(instant(),z);}
        @Override public Instant instant(){return ticking?value.get().plusNanos(System.nanoTime()-nanos):value.get();}
    }
    @TestConfiguration(proxyBeanMethods=false) static class TimeConfiguration {@Bean @Primary ReportTime reportTime(){return new ReportTime();}}
    @DynamicPropertySource static void database(DynamicPropertyRegistry r){
        String original=System.getenv("DB_TEST_URL"),u=System.getenv("DB_TEST_USERNAME"),p=System.getenv("DB_TEST_PASSWORD");
        try(var c=java.sql.DriverManager.getConnection(original,u,p);var s=c.createStatement()){s.execute("CREATE DATABASE "+SCHEMA+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");}catch(java.sql.SQLException e){throw new IllegalStateException(e);}
        int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);
        r.add("spring.datasource.url",()->address.substring(0,address.lastIndexOf('/')+1)+SCHEMA+(q<0?"":original.substring(q)));
        r.add("spring.datasource.username",()->u);r.add("spring.datasource.password",()->p);
        r.add("fragpicker.integrations.chat.enabled",()->false);r.add("fragpicker.knowledge.index.enabled",()->false);
    }
    @BeforeEach void reset(){time.set(Instant.now());}
    @AfterEach void cleanup(){jdbc.execute("DROP TRIGGER IF EXISTS fixture_report_receipt");jdbc.execute("DROP TRIGGER IF EXISTS fixture_report_complete");for(long id:owners)jdbc.update("DELETE FROM users WHERE id=?",id);}
    @AfterAll static void drop()throws Exception{try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}}
    static String key(){return UUID.randomUUID().toString();}
    long owner(){var u=new UserAccount();String n="pr_"+key().substring(0,12);u.setUsername(n);u.setUsernameNormalized(n);u.setPasswordHash("fixture-only");users.insert(u);owners.add(u.getId());return u.getId();}
    record F(long owner,long video,long segment,long card){}
    F fixture(){return fixture(owner());}
    F fixture(long owner){long video=submissions.submit(owner,key(),new SubmissionRequest("https://b23.tv/"+key(),"private-url-note")).fragmentId();knowledge.insert(video,owner,5000,"private-summary","[]");knowledge.insertSentence(video,owner,0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,0,5000,"导数描述函数的瞬时变化率。"));jdbc.update("UPDATE fragments SET status='READY',created_at='2024-01-01 00:00:00' WHERE id=?",video);jdbc.update("UPDATE submission_requests SET created_at='2024-01-01 00:00:00' WHERE fragment_id=?",video);long segment=segments.save(owner,new SegmentService.Draft(video,1000L,2000L,"private-segment-note")).id();jdbc.update("UPDATE knowledge_segments SET created_at='2024-01-01 00:00:00' WHERE id=?",segment);long card=cards.create(owner,new ReviewCardService.Create(segment,key(),"private-question","private-answer")).detail().card().id();jdbc.update("UPDATE review_cards SET created_at='2024-01-01 00:00:00',updated_at='2024-01-01 00:00:00' WHERE id=?",card);return new F(owner,video,segment,card);}
    PeriodicReportService.Build build(String key,String kind,LocalDate date,long revision){return new PeriodicReportService.Build(key,kind,date,revision,true);}
    PeriodicReportService.Mutation create(F f){return reports.build(f.owner(),build(key(),"MONTH",JAN,0));}
    long complete(F f){long id=create(f).report().id();org.assertj.core.api.Assertions.assertThat(executor.runOnce()).isTrue();return id;}
    void review(F f,Instant at){reviews.submit(f.owner(),f.card(),new ReviewScheduleService.Submit(key(),1L,"GOOD",at));}
    long count(String table,long owner){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE user_id=?",Long.class,owner);}
    record Login(long id,String token){}
    Login login(){var body=Map.of("username","prhttp_"+key().substring(0,8),"password","Integration-password-123");long id=http.postForEntity("/api/v1/auth/register",body,JsonNode.class).getBody().path("id").asLong();owners.add(id);return new Login(id,http.postForEntity("/api/v1/auth/login",body,JsonNode.class).getBody().path("accessToken").asText());}
    ResponseEntity<JsonNode> call(Login u,HttpMethod method,String path,Object body){var h=new HttpHeaders();h.setBearerAuth(u.token());h.setContentType(MediaType.APPLICATION_JSON);return http.exchange("/api/v1/reports"+path,method,new HttpEntity<>(body,h),JsonNode.class);}
}

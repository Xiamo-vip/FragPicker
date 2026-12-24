package com.fragpicker.sync;

import com.fasterxml.jackson.databind.JsonNode;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.KnowledgeResultMapper;
import com.fragpicker.knowledge.segment.*;
import com.fragpicker.review.*;
import com.fragpicker.user.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;
import static com.fragpicker.sync.OfflineReviewProtocol.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database") @EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class SyncIdentityIntegrationTest {
    private static final String SCHEMA="fragpicker_instance_"+UUID.randomUUID().toString().replace("-","");
    private static final Instant START=Instant.parse("2024-01-01T12:00:00Z");
    @Autowired SyncIdentityService identity;@Autowired SyncIdentityMapper identities;@Autowired OfflineReviewWriter writer;
    @Autowired OfflineReviewSync sync;@Autowired OfflineReviewReader reader;@Autowired ReviewCardService cards;
    @Autowired ReviewScheduleService reviews;@Autowired SegmentService segments;@Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;@Autowired UserAccountMapper users;@Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;@Autowired PlatformTransactionManager transactions;@Autowired com.zaxxer.hikari.HikariDataSource source;
    private final List<Long> owners=new ArrayList<>();private String original;
    static String url(String name){String u=System.getenv("DB_TEST_URL");int q=u.indexOf('?');String a=q<0?u:u.substring(0,q);return a.substring(0,a.lastIndexOf('/')+1)+name+(q<0?"":u.substring(q));}
    static java.sql.Connection admin()throws Exception{return java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));}
    @DynamicPropertySource static void database(DynamicPropertyRegistry r){try(var c=admin();var s=c.createStatement()){s.execute("CREATE DATABASE "+SCHEMA+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");}catch(Exception e){throw new IllegalStateException(e);}r.add("spring.datasource.url",()->url(SCHEMA));r.add("spring.datasource.username",()->System.getenv("DB_TEST_USERNAME"));r.add("spring.datasource.password",()->System.getenv("DB_TEST_PASSWORD"));r.add("fragpicker.integrations.chat.enabled",()->false);r.add("fragpicker.knowledge.index.enabled",()->false);}
    @BeforeEach void before(){original=identity.current();}
    @AfterEach void cleanup(){jdbc.update("INSERT INTO server_instance (id,instance_id) VALUES (1,?) ON DUPLICATE KEY UPDATE instance_id=VALUES(instance_id)",original);for(long id:owners)jdbc.update("DELETE FROM users WHERE id=?",id);}
    @AfterAll static void drop()throws Exception{try(var c=admin();var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}}
    String key(){return UUID.randomUUID().toString();}
    long owner(){var u=new UserAccount();String n="si_"+key().substring(0,12);u.setUsername(n);u.setUsernameNormalized(n);u.setPasswordHash("fixture-placeholder");users.insert(u);owners.add(u.getId());return u.getId();}
    ReviewCardService.Card card(long owner){var v=submissions.submit(owner,key(),new SubmissionRequest("https://b23.tv/"+key(),null));knowledge.insert(v.fragmentId(),owner,5000,"instance fixture","[]");jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",v.fragmentId());var s=segments.save(owner,new SegmentService.Draft(v.fragmentId(),1000L,3000L,"instance source"));var c=cards.create(owner,new ReviewCardService.Create(s.id(),key(),"instance question","instance answer")).detail().card();jdbc.update("UPDATE review_cards SET created_at=?,updated_at=? WHERE id=?",LocalDateTime.ofInstant(START.minusSeconds(1),ZoneOffset.UTC),LocalDateTime.ofInstant(START.minusSeconds(1),ZoneOffset.UTC),c.id());return cards.get(owner,c.id()).card();}
    Entry event(ReviewCardService.Card c){return new Entry(key(),c.id(),c.revision(),"GOOD",START,FsrsEngine.VERSION);}
    Batch batch(Entry e){return new Batch(VERSION,List.of(e));}
    void code(Runnable r,HttpStatus status,String code){assertThatThrownBy(r::run).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.status()).isEqualTo(status);assertThat(e.code()).isEqualTo(code);});}
    long count(long owner){return jdbc.queryForObject("SELECT COUNT(*) FROM review_events WHERE user_id=?",Long.class,owner);}
    HttpHeaders login(){var a=Map.of("username","identity_"+key().substring(0,8),"password","Identity-fixture-123!");long id=http.postForEntity("/api/v1/auth/register",a,JsonNode.class).getBody().path("id").asLong();owners.add(id);var h=new HttpHeaders();h.setBearerAuth(http.postForEntity("/api/v1/auth/login",a,JsonNode.class).getBody().path("accessToken").asText());h.setContentType(MediaType.APPLICATION_JSON);return h;}
    @Test void singletonPersistsAcrossReadersAndUnrelatedUserChanges(){String a=identity.current();assertThat(UUID.fromString(a).toString()).isEqualTo(a);assertThat(new SyncIdentityService(identities).current()).isEqualTo(a);owner();assertThat(identity.current()).isEqualTo(a);assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM server_instance",Integer.class)).isOne();assertThatThrownBy(()->jdbc.update("INSERT INTO server_instance(id,instance_id) VALUES (2,?)",key())).isInstanceOfSatisfying(org.springframework.dao.DataAccessException.class,ex->assertThat(ex.getRootCause()).isInstanceOfSatisfying(java.sql.SQLException.class,sql->assertThat(sql.getErrorCode()).isEqualTo(3819)));}
    @Test void upgradeFrom55CreatesExactlyOneIdentityWithoutTouchingExistingUsers()throws Exception {
        String name=SCHEMA+"_upgrade";
        try(var c=admin();var s=c.createStatement()){s.execute("CREATE DATABASE "+name+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");}
        try {
            String u=System.getenv("DB_TEST_USERNAME"),p=System.getenv("DB_TEST_PASSWORD");
            Flyway.configure().dataSource(url(name),u,p).target("55").load().migrate();
            String first;
            try(var c=java.sql.DriverManager.getConnection(url(name),u,p);var s=c.createStatement()) {
                s.execute("INSERT INTO users(id,username,username_normalized,password_hash) VALUES (1,'identity_upgrade','identity_upgrade','fixture')");
            }
            var f=Flyway.configure().dataSource(url(name),u,p).target("58").load();
            assertThat(f.migrate().migrationsExecuted).isEqualTo(3); // V56 identity plus V57/V58 frame upgrades.
            f.validate();assertThat(f.info().current().getVersion().toString()).isEqualTo("58");
            try(var c=java.sql.DriverManager.getConnection(url(name),u,p);var s=c.createStatement();
                var row=s.executeQuery("SELECT instance_id,(SELECT username FROM users WHERE id=1) AS username FROM server_instance WHERE id=1")) {
                assertThat(row.next()).isTrue();first=row.getString(1);assertThat(first).isNotEqualTo(original);
                assertThat(UUID.fromString(first).toString()).isEqualTo(first);assertThat(row.getString(2)).isEqualTo("identity_upgrade");
                assertThat(row.next()).isFalse();
            }
            assertThat(f.migrate().migrationsExecuted).isZero();
            try(var c=java.sql.DriverManager.getConnection(url(name),u,p);var s=c.createStatement();var row=s.executeQuery("SELECT instance_id FROM server_instance")) {
                assertThat(row.next()).isTrue();assertThat(row.getString(1)).isEqualTo(first);assertThat(row.next()).isFalse();
            }
        } finally {try(var c=admin();var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+name);}}
    }
    @Test void guardedUploadAndReadsRejectDifferentInstancesWithoutChangingLedger(){long u=owner();var c=card(u);var e=event(c);String wrong=key();code(()->sync.upload(u,batch(e),wrong),HttpStatus.CONFLICT,"SYNC_INSTANCE_CHANGED");code(()->writer.submit(u,e,wrong),HttpStatus.CONFLICT,"SYNC_INSTANCE_CHANGED");code(()->reader.state(u,new Cards(VERSION,List.of(c.id())),wrong),HttpStatus.CONFLICT,"SYNC_INSTANCE_CHANGED");code(()->reader.receipts(u,new Receipts(VERSION,List.of(e.eventId())),wrong),HttpStatus.CONFLICT,"SYNC_INSTANCE_CHANGED");assertThat(count(u)).isZero();assertThat(sync.upload(u,batch(e),original).results().getFirst().status()).isEqualTo("APPLIED");assertThat(sync.upload(u,batch(e),original).results().getFirst().status()).isEqualTo("REUSED");assertThat(count(u)).isOne();}
    @Test void writeTransactionChecksAgainAfterAnEarlierPreflight(){long u=owner();var c=card(u);var e=event(c);identity.requireExpected(original);jdbc.update("UPDATE server_instance SET instance_id=? WHERE id=1",key());code(()->writer.submit(u,e,original),HttpStatus.CONFLICT,"SYNC_INSTANCE_CHANGED");assertThat(count(u)).isZero();assertThat(sync.upload(u,batch(e)).results().getFirst().status()).isEqualTo("APPLIED");}
    @Test void sharedIdentityRowLockLastsUntilScoringTransactionCommit()throws Exception{long u=owner();var c=card(u);var e=event(c);var tx=new TransactionTemplate(transactions);tx.execute(status->{writer.submit(u,e,original);try(var pool=Executors.newSingleThreadExecutor()){int result=pool.submit(()->{try(var connection=java.sql.DriverManager.getConnection(source.getJdbcUrl(),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var statement=connection.createStatement()){statement.execute("SET SESSION innodb_lock_wait_timeout=1");try{statement.executeUpdate("UPDATE server_instance SET instance_id='20000000-0000-4000-8000-000000000001' WHERE id=1");return 0;}catch(java.sql.SQLException ex){return ex.getErrorCode();}}}).get(10,TimeUnit.SECONDS);assertThat(result).isEqualTo(1205);}catch(Exception ex){throw new IllegalStateException(ex);}return null;});assertThat(count(u)).isOne();assertThat(jdbc.update("UPDATE server_instance SET instance_id=? WHERE id=1",key())).isOne();}
    @Test void missingOrInvalidIdentityDoesNotSilentlyCreateANewInstance(){jdbc.update("DELETE FROM server_instance WHERE id=1");assertThatThrownBy(identity::current).isInstanceOf(IllegalStateException.class);assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM server_instance",Integer.class)).isZero();jdbc.update("INSERT INTO server_instance(id,instance_id) VALUES(1,'invalid')");assertThatThrownBy(identity::current).isInstanceOf(IllegalStateException.class);}
    @Test void authenticatedHttpIdentityAndBoundSyncKeepLegacyBodiesCompatible(){assertThat(http.getForEntity("/api/v1/sync/identity",JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);HttpHeaders h=login();long u=owners.getLast();var found=http.exchange("/api/v1/sync/identity",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class);assertThat(found.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(found.getHeaders().getCacheControl()).isEqualTo("no-store");assertThat(found.getBody().path("version").asText()).isEqualTo("SERVER_IDENTITY_V1");assertThat(found.getBody().path("instanceId").asText()).isEqualTo(original);var c=card(u);var e=event(c);for(String bad:List.of("bad",key(),original+","+original)){h.set(SyncIdentityService.HEADER,bad);var response=http.exchange("/api/v1/sync/reviews",HttpMethod.POST,new HttpEntity<>(batch(e),h),JsonNode.class);assertThat(response.getStatusCode()).isEqualTo(bad.length()==36?HttpStatus.CONFLICT:HttpStatus.BAD_REQUEST);assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");assertThat(count(u)).isZero();}h.set(SyncIdentityService.HEADER,original);assertThat(http.exchange("/api/v1/sync/reviews",HttpMethod.POST,new HttpEntity<>(batch(e),h),JsonNode.class).getBody().path("results").get(0).path("status").asText()).isEqualTo("APPLIED");h.remove(SyncIdentityService.HEADER);assertThat(http.exchange("/api/v1/sync/reviews",HttpMethod.POST,new HttpEntity<>(batch(e),h),JsonNode.class).getBody().path("results").get(0).path("status").asText()).isEqualTo("REUSED");assertThat(count(u)).isOne();jdbc.update("UPDATE users SET enabled=false WHERE id=?",u);assertThat(http.exchange("/api/v1/sync/identity",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);}
}

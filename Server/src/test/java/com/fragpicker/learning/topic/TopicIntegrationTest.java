package com.fragpicker.learning.topic;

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
@EnabledIfEnvironmentVariable(named="DB_TEST_URL", matches=".+")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class TopicIntegrationTest {
    private static final String SCHEMA="fragpicker_topics_"+UUID.randomUUID().toString().replace("-", "");
    @Autowired TopicService topics;
    @Autowired SegmentService segments;
    @Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired UserAccountMapper users;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;
    @Autowired com.fragpicker.ingestion.deletion.DeletionService deletions;
    final List<Long> owners=new ArrayList<>();
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        String original=System.getenv("DB_TEST_URL"),user=System.getenv("DB_TEST_USERNAME"),password=System.getenv("DB_TEST_PASSWORD");
        try(var c=java.sql.DriverManager.getConnection(original,user,password);var s=c.createStatement()) {
            s.execute("CREATE DATABASE "+SCHEMA+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        } catch(java.sql.SQLException e) { throw new IllegalStateException(e); }
        int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);
        r.add("spring.datasource.url",()->address.substring(0,address.lastIndexOf('/')+1)+SCHEMA+(q<0?"":original.substring(q)));
        r.add("spring.datasource.username",()->user);r.add("spring.datasource.password",()->password);
        r.add("fragpicker.integrations.chat.enabled",()->false);r.add("fragpicker.knowledge.index.enabled",()->false);
    }
    @AfterEach void cleanup() { for(long owner:owners)jdbc.update("DELETE FROM users WHERE id=?",owner); }
    @AfterAll static void drop() throws Exception {
        try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}
    }
    long owner() {
        var u=new UserAccount();String name="top_"+UUID.randomUUID().toString().substring(0,12);
        u.setUsername(name);u.setUsernameNormalized(name);u.setPasswordHash("fixture-placeholder");users.insert(u);owners.add(u.getId());return u.getId();
    }
    long video(long owner) { return submissions.submit(owner,UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID(),null)).fragmentId(); }
    SegmentService.Saved source(long owner) {
        long id=video(owner);knowledge.insert(id,owner,10000,"原始摘要","[]");
        knowledge.insertSentence(id,owner,0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,1000,4000,"导数描述瞬时变化率。"));
        jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",id);
        return segments.save(owner,new SegmentService.Draft(id,1000L,3000L,"我的笔记"));
    }
    TopicService.Create draft(String name) { return new TopicService.Create(UUID.randomUUID().toString(),name,"说明"); }
    TopicService.Topic create(long owner,String name) { return topics.create(owner,draft(name)); }
    TopicService.Topic add(long owner,TopicService.Topic t,long video) { return topics.add(owner,t.id(),video,new TopicService.Membership(t.revision())); }
    void code(Runnable work,HttpStatus status,String code) {
        assertThatThrownBy(work::run).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.status()).isEqualTo(status);assertThat(e.code()).isEqualTo(code);});
    }
    long count(String table,long owner) { return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE user_id=?",Long.class,owner); }

    @Test void emptyLibraryIsReadOnlyAndNeverInventsPlansOrLearning() {
        long owner=owner();assertThat(topics.page(owner,null,null,null,20).items()).isEmpty();
        for(String table:List.of("learning_topics","learning_topic_fragments","knowledge_segments","review_cards","review_events","model_usage","feynman_generation_jobs"))assertThat(count(table,owner)).as(table).isZero();
    }
    @Test void createIsIdempotentAcrossRenameAndConflictingPayloadDoesNotDuplicate() {
        long owner=owner();var draft=draft("  七天 Redis  ");var created=topics.create(owner,draft);
        assertThat(created.name()).isEqualTo("七天 Redis");assertThat(created.description()).isEqualTo("说明");assertThat(created.revision()).isOne();
        var changed=topics.edit(owner,created.id(),new TopicService.Edit(created.revision(),"项目参考","修改说明"));
        assertThat(topics.create(owner,draft)).isEqualTo(changed);
        code(()->topics.create(owner,new TopicService.Create(draft.requestKey(),"另一专题","说明")),HttpStatus.CONFLICT,"TOPIC_REQUEST_REUSED");assertThat(count("learning_topics",owner)).isOne();
    }
    @Test void namesAreUniquePerOwnerCaseSensitiveAndCanBeReusedAfterDelete() {
        long owner=owner(),other=owner();var a=create(owner,"Redis");create(other,"Redis");create(owner,"redis");
        code(()->create(owner,"Redis"),HttpStatus.CONFLICT,"TOPIC_NAME_EXISTS");
        var second=create(owner,"Java");code(()->topics.edit(owner,second.id(),new TopicService.Edit(1L,"Redis","说明")),HttpStatus.CONFLICT,"TOPIC_NAME_EXISTS");
        assertThat(topics.get(owner,second.id()).revision()).isOne();topics.delete(owner,a.id(),a.revision());assertThat(create(owner,"Redis").id()).isNotEqualTo(a.id());
    }
    @Test void deleteClearsOnlyTopicAndKeepsCreationReceiptToBlockAccidentalRecreation() {
        long owner=owner();var d=draft("毕业设计");var t=topics.create(owner,d);var source=source(owner);t=add(owner,t,source.fragmentId());long revision=t.revision();
        topics.delete(owner,t.id(),revision);topics.delete(owner,t.id(),revision);assertThat(count("learning_topic_fragments",owner)).isZero();
        assertThat(jdbc.queryForMap("SELECT name,description,deleted_at FROM learning_topics WHERE id=?",t.id())).satisfies(row->{assertThat(row.get("name")).isEqualTo("");assertThat(row.get("description")).isEqualTo("");assertThat(row.get("deleted_at")).isNotNull();});
        long id=t.id();code(()->topics.get(owner,id),HttpStatus.NOT_FOUND,"TOPIC_UNAVAILABLE");code(()->topics.create(owner,d),HttpStatus.GONE,"TOPIC_DELETED");
        assertThat(topics.page(owner,null,null,null,20).items()).isEmpty();assertThat(segments.detail(owner,source.id()).segment().id()).isEqualTo(source.id());
        assertThat(count("fragments",owner)).isOne();assertThat(count("knowledge_segments",owner)).isOne();
    }
    @Test void sameVideoCanBelongToMultipleTopicsWithoutCopyingKnowledge() {
        long owner=owner();var s=source(owner);var a=add(owner,create(owner,"课程"),s.fragmentId());var b=add(owner,create(owner,"考试"),s.fragmentId());
        for(var t:List.of(a,b)) { assertThat(t.fragmentCount()).isOne();assertThat(t.segmentCount()).isOne();assertThat(topics.segments(owner,t.id(),null,null,20,null).items()).containsExactly(s); }
        segments.change(owner,s.id(),new SegmentService.Edit(s.revision(),"更正后的笔记"));
        for(var t:List.of(a,b))assertThat(topics.segments(owner,t.id(),null,null,20,null).items()).singleElement().satisfies(row->assertThat(row.note()).isEqualTo("更正后的笔记"));
        assertThat(count("knowledge_segments",owner)).isOne();assertThat(count("learning_topic_fragments",owner)).isEqualTo(2);
        assertThat(topics.page(owner,null,s.fragmentId(),null,20).items()).extracting(TopicService.Topic::id).containsExactly(b.id(),a.id());
    }
    @Test void laterSegmentsAppearAndDeletedSourcesDisappearWithoutFakeCompletionOrStaleCopies() {
        long owner=owner();long queued=video(owner);var t=add(owner,create(owner,"待学习"),queued);
        assertThat(topics.videos(owner,t.id(),null,20,null).items()).singleElement().satisfies(v->{assertThat(v.status()).isEqualTo("QUEUED");assertThat(v.segmentCount()).isZero();});
        assertThat(topics.segments(owner,t.id(),null,null,20,null).items()).isEmpty();knowledge.insert(queued,owner,10000,"摘要","[]");jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",queued);
        var s=segments.save(owner,new SegmentService.Draft(queued,1000L,3000L,"笔记"));assertThat(topics.get(owner,t.id()).segmentCount()).isOne();
        segments.remove(owner,s.id());assertThat(topics.get(owner,t.id()).segmentCount()).isZero();assertThat(topics.get(owner,t.id()).fragmentCount()).isOne();
        deletions.delete(owner,queued);assertThat(topics.get(owner,t.id()).fragmentCount()).isZero();assertThat(topics.videos(owner,t.id(),null,20,null).items()).isEmpty();
    }
    @Test void membershipReplayAndVersionConflictNeverUndoNewerUserChoices() {
        long owner=owner();var t=create(owner,"专题");long v=video(owner);var added=add(owner,t,v);
        assertThat(add(owner,t,v)).isEqualTo(added);var removed=topics.remove(owner,t.id(),v,added.revision());
        assertThat(topics.remove(owner,t.id(),v,added.revision())).isEqualTo(removed);
        code(()->add(owner,t,v),HttpStatus.CONFLICT,"TOPIC_CHANGED");assertThat(topics.get(owner,t.id()).fragmentCount()).isZero();
        code(()->topics.delete(owner,t.id(),t.revision()),HttpStatus.CONFLICT,"TOPIC_CHANGED");
        code(()->topics.edit(owner,t.id(),new TopicService.Edit(1L,"新名","说明")),HttpStatus.CONFLICT,"TOPIC_CHANGED");
    }
    @Test void metadataIdenticalImmediateReplayDoesNotIncrementOrOverwrite() {
        long owner=owner();var t=create(owner,"原名");var e=new TopicService.Edit(1L,"新名","新说明");var updated=topics.edit(owner,t.id(),e);
        assertThat(topics.edit(owner,t.id(),e)).isEqualTo(updated);assertThat(updated.revision()).isEqualTo(2);
        var newer=topics.edit(owner,t.id(),new TopicService.Edit(2L,"更新名","说明"));
        code(()->topics.edit(owner,t.id(),e),HttpStatus.CONFLICT,"TOPIC_CHANGED");assertThat(topics.get(owner,t.id())).isEqualTo(newer);
    }
    @Test void concurrentCreationSameKeyProducesOneTopic() throws Exception {
        long owner=owner();var draft=draft("并发专题");var start=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(4);
        try { var futures=new ArrayList<Future<TopicService.Topic>>();for(int i=0;i<4;i++)futures.add(pool.submit(()->{start.await();return topics.create(owner,draft);}));start.countDown();var ids=new HashSet<Long>();for(var f:futures)ids.add(f.get(30,TimeUnit.SECONDS).id());assertThat(ids).hasSize(1);assertThat(count("learning_topics",owner)).isOne(); }
        finally { pool.shutdownNow(); }
    }
    @Test void concurrentMembershipAndEditRespectSingleRevision() throws Exception {
        long owner=owner();var t=create(owner,"专题");long a=video(owner),b=video(owner);var start=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try { var futures=new ArrayList<Future<String>>();for(long v:List.of(a,b))futures.add(pool.submit(()->{start.await();try{add(owner,t,v);return "OK";}catch(ApiException error){return error.code();}}));start.countDown();var results=new ArrayList<String>();for(var f:futures)results.add(f.get(30,TimeUnit.SECONDS));assertThat(results).containsExactlyInAnyOrder("OK","TOPIC_CHANGED");assertThat(topics.get(owner,t.id()).fragmentCount()).isOne(); }
        finally { pool.shutdownNow(); }
    }
    @Test void concurrentExistingSourceDeletionAndMembershipNeverLeaveAnOrphan() throws Exception {
        long owner=owner();var t=create(owner,"来源删除竞争");long video=source(owner).fragmentId();var start=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try {
            var added=pool.submit(()->{start.await();try{add(owner,t,video);return "OK";}catch(ApiException e){return e.code();}});
            var removed=pool.submit(()->{start.await();return deletions.delete(owner,video);});start.countDown();
            assertThat(added.get(30,TimeUnit.SECONDS)).isIn("OK","TOPIC_SOURCE_UNAVAILABLE");assertThat(removed.get(30,TimeUnit.SECONDS).status()).isEqualTo("DELETED");
            assertThat(topics.get(owner,t.id()).fragmentCount()).isZero();assertThat(topics.get(owner,t.id()).segmentCount()).isZero();assertThat(count("learning_topic_fragments",owner)).isZero();
        } finally { pool.shutdownNow(); }
    }
    @Test void foreignTopicsAndVideosNeverLeakOrChangeAndDatabaseEnforcesCompositeOwnership() {
        long owner=owner(),other=owner();var t=create(owner,"私有专题");var s=source(other);
        code(()->topics.get(other,t.id()),HttpStatus.NOT_FOUND,"TOPIC_UNAVAILABLE");code(()->topics.videos(other,t.id(),null,20,null),HttpStatus.NOT_FOUND,"TOPIC_UNAVAILABLE");
        code(()->topics.segments(other,t.id(),null,null,20,null),HttpStatus.NOT_FOUND,"TOPIC_UNAVAILABLE");code(()->topics.edit(other,t.id(),new TopicService.Edit(1L,"偷改","")),HttpStatus.NOT_FOUND,"TOPIC_UNAVAILABLE");
        code(()->topics.delete(other,t.id(),1L),HttpStatus.NOT_FOUND,"TOPIC_UNAVAILABLE");code(()->add(other,t,s.fragmentId()),HttpStatus.NOT_FOUND,"TOPIC_UNAVAILABLE");code(()->add(owner,t,s.fragmentId()),HttpStatus.NOT_FOUND,"TOPIC_SOURCE_UNAVAILABLE");
        assertThat(topics.page(other,null,s.fragmentId(),null,20).items()).isEmpty();assertThat(topics.get(owner,t.id()).revision()).isOne();
        assertThatThrownBy(()->jdbc.update("INSERT INTO learning_topic_fragments(topic_id,user_id,fragment_id,joined_at) VALUES(?,?,?,UTC_TIMESTAMP(3))",t.id(),owner,s.fragmentId())).isInstanceOf(org.springframework.dao.DataAccessException.class);
        assertThatThrownBy(()->jdbc.update("INSERT INTO learning_topic_fragments(topic_id,user_id,fragment_id,joined_at) VALUES(?,?,?,UTC_TIMESTAMP(3))",t.id(),other,s.fragmentId())).isInstanceOf(org.springframework.dao.DataAccessException.class);
    }
    @Test void boundedKeysetPagesAndLiteralFiltersDoNotBroadenScope() {
        long owner=owner(),other=owner();var a=create(owner,"数学_%");var b=create(owner,"数学二");var c=create(owner,"编程");create(other,"其他人的数学_%");
        var first=topics.page(owner,null,null,null,2);assertThat(first.items()).extracting(TopicService.Topic::id).containsExactly(c.id(),b.id());assertThat(first.nextBefore()).isEqualTo(b.id());
        assertThat(topics.page(owner,null,null,first.nextBefore(),2).items()).extracting(TopicService.Topic::id).containsExactly(a.id());
        assertThat(topics.page(owner,"_%",null,null,20).items()).extracting(TopicService.Topic::id).containsExactly(a.id());assertThat(topics.page(owner,"' OR 1=1",null,null,20).items()).isEmpty();
        for(int limit:List.of(-1,0,51,Integer.MAX_VALUE))code(()->topics.page(owner,null,null,null,limit),HttpStatus.BAD_REQUEST,"INVALID_TOPIC");
        code(()->topics.page(owner,null,null,0L,20),HttpStatus.BAD_REQUEST,"INVALID_TOPIC");code(()->topics.page(owner,"x".repeat(129),null,null,20),HttpStatus.BAD_REQUEST,"INVALID_TOPIC");
    }
    @Test void videoAndSegmentPagingUsesDistinctLiveIdsAndFiltersOnlyWithinTopic() {
        long owner=owner();var a=source(owner);var b=source(owner);var excluded=source(owner);var t=add(owner,add(owner,create(owner,"数学"),a.fragmentId()),b.fragmentId());
        var first=topics.videos(owner,t.id(),null,1,null);assertThat(first.items()).extracting(TopicService.Video::fragmentId).containsExactly(b.fragmentId());assertThat(first.nextBefore()).isEqualTo(b.fragmentId());
        assertThat(topics.videos(owner,t.id(),first.nextBefore(),1,null).items()).extracting(TopicService.Video::fragmentId).containsExactly(a.fragmentId());
        var sf=topics.segments(owner,t.id(),null,null,1,"我的笔记");assertThat(sf.items()).containsExactly(b);assertThat(sf.nextBefore()).isEqualTo(b.id());
        assertThat(topics.segments(owner,t.id(),null,sf.nextBefore(),1,"我的笔记").items()).containsExactly(a);assertThat(topics.segments(owner,t.id(),excluded.fragmentId(),null,20,null).items()).isEmpty();
        assertThat(topics.segments(owner,t.id(),a.fragmentId(),null,20,null).items()).containsExactly(a);
    }
    @Test void unicodeLimitsRejectInvisibleAndMalformedInputWithoutWriting() {
        long owner=owner();for(String name:List.of("", "  ","\u200B\u00A0","a\nname","a\0name","\uD800","x".repeat(81)))
            code(()->create(owner,name),HttpStatus.BAD_REQUEST,"INVALID_TOPIC");
        code(()->topics.create(owner,new TopicService.Create("not-a-uuid","专题","")),HttpStatus.BAD_REQUEST,"INVALID_TOPIC");
        code(()->topics.create(owner,new TopicService.Create(UUID.randomUUID().toString(),"专题","x".repeat(2001))),HttpStatus.BAD_REQUEST,"INVALID_TOPIC");
        assertThat(count("learning_topics",owner)).isZero();String emoji="\uD83C\uDF1F".repeat(80);assertThat(create(owner,emoji).name()).isEqualTo(emoji);
        var t=topics.create(owner,new TopicService.Create(UUID.randomUUID().toString(),"中文专题","行一\n行二\t说明"));assertThat(t.description()).contains("\n","\t");
        assertThat(new TopicService.Create("key","私密名称","私密说明").toString()).doesNotContain("私密");
    }
    @Test void invalidRevisionsAndDisabledOwnersDoNotWrite() {
        long owner=owner();var t=create(owner,"专题");long v=video(owner);
        for(Long revision:new Long[]{null,0L,-1L}) { code(()->topics.add(owner,t.id(),v,new TopicService.Membership(revision)),HttpStatus.BAD_REQUEST,"INVALID_TOPIC");code(()->topics.delete(owner,t.id(),revision),HttpStatus.BAD_REQUEST,"INVALID_TOPIC"); }
        jdbc.update("UPDATE users SET enabled=false WHERE id=?",owner);code(()->create(owner,"其他专题"),HttpStatus.UNAUTHORIZED,"SESSION_INVALID");code(()->add(owner,t,v),HttpStatus.UNAUTHORIZED,"SESSION_INVALID");assertThat(count("learning_topic_fragments",owner)).isZero();
    }
    @Test void userDeletionCascadesTopicsAndMembersWithoutChangingOtherAccounts() {
        long owner=owner(),other=owner();var a=add(owner,create(owner,"专题"),source(owner).fragmentId());var b=add(other,create(other,"专题"),source(other).fragmentId());
        jdbc.update("DELETE FROM users WHERE id=?",owner);assertThat(count("learning_topics",owner)).isZero();assertThat(count("learning_topic_fragments",owner)).isZero();assertThat(topics.get(other,b.id()).fragmentCount()).isOne();
    }
    record Login(long id,String token) {}
    Login login() {
        var input=Map.of("username","tp_"+UUID.randomUUID().toString().substring(0,8),"password","Integration-password-123");
        var registered=http.postForEntity("/api/v1/auth/register",input,JsonNode.class);assertThat(registered.getStatusCode().is2xxSuccessful()).isTrue();long id=registered.getBody().path("id").asLong();owners.add(id);
        return new Login(id,http.postForEntity("/api/v1/auth/login",input,JsonNode.class).getBody().path("accessToken").asText());
    }
    ResponseEntity<JsonNode> call(Login owner,HttpMethod method,String path,Object body) {
        var headers=new HttpHeaders();headers.setBearerAuth(owner.token());headers.setContentType(MediaType.APPLICATION_JSON);
        return http.exchange("/api/v1/topics"+path,method,new HttpEntity<>(body,headers),JsonNode.class);
    }
    @Test void realHttpCrudMembershipAndSegmentsBindIdentityAndNeverExposePrivateStorage() {
        var owner=login();var other=login();var s=source(owner.id());var foreign=create(other.id(),"其他人的秘密");
        var result=call(owner,HttpMethod.POST,"",Map.of("requestKey",UUID.randomUUID().toString(),"name","HTTP专题","description","说明","userId",other.id()));
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");long id=result.getBody().path("id").asLong();
        assertThat(topics.get(owner.id(),id).name()).isEqualTo("HTTP专题");assertThat(call(other,HttpMethod.GET,"/"+id,null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        var added=call(owner,HttpMethod.PUT,"/"+id+"/fragments/"+s.fragmentId(),Map.of("revision",1));assertThat(added.getBody().path("fragmentCount").asLong()).isOne();
        var page=call(owner,HttpMethod.GET,"/"+id+"/segments?userId="+other.id(),null);assertThat(page.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(page.getBody().path("items").get(0).path("id").asLong()).isEqualTo(s.id());
        var videos=call(owner,HttpMethod.GET,"/"+id+"/fragments",null);assertThat(videos.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(videos.getHeaders().getCacheControl()).isEqualTo("no-store");assertThat(videos.getBody().toString()).doesNotContain("objectKey","videoUrl","requestHash","requestKey","其他人的秘密");
        assertThat(call(owner,HttpMethod.GET,"?userId="+other.id(),null).getBody().path("items")).hasSize(1);
        assertThat(call(owner,HttpMethod.DELETE,"/"+id+"/fragments/"+s.fragmentId()+"?expectedRevision=2",null).getStatusCode()).isEqualTo(HttpStatus.OK);
        var edited=call(owner,HttpMethod.PUT,"/"+id,Map.of("revision",3,"name","改名","description",""));assertThat(edited.getBody().path("revision").asLong()).isEqualTo(4);
        var deleted=call(owner,HttpMethod.DELETE,"/"+id+"?expectedRevision=4",null);assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);assertThat(deleted.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(call(owner,HttpMethod.GET,"/"+foreign.id(),null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);assertThat(count("model_usage",owner.id())).isZero();assertThat(count("review_events",owner.id())).isZero();
    }
    @Test void realHttpAuthenticationAndMalformedInputCannotMutateTopics() {
        var owner=login();var t=create(owner.id(),"专题");
        assertThat(http.getForEntity("/api/v1/topics",JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(call(owner,HttpMethod.POST,"",Map.of("name","缺少标识")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(owner,HttpMethod.PUT,"/"+t.id(),Map.of("name","缺少版本")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(owner,HttpMethod.DELETE,"/"+t.id(),null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(owner,HttpMethod.GET,"?limit=51",null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(owner,HttpMethod.GET,"/-1",null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(topics.get(owner.id(),t.id()).revision()).isOne();
    }
}

package com.fragpicker.learning.plan;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.KnowledgeResultMapper;
import com.fragpicker.knowledge.index.VectorCodec;
import com.fragpicker.knowledge.segment.*;
import com.fragpicker.learning.topic.*;
import com.fragpicker.review.*;
import com.fragpicker.user.*;
import java.time.*;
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
import static com.fragpicker.learning.plan.LearningPlan.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class LearningPlanIntegrationTest {
    private static final String SCHEMA="fragpicker_plans_"+UUID.randomUUID().toString().replace("-","");
    @Autowired LearningPlanPreviewService previews;
    @Autowired LearningPlanService plans;
    @Autowired TopicService topics;
    @Autowired SegmentService segments;
    @Autowired ReviewCardService cards;
    @Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired UserAccountMapper users;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;
    @Autowired ObjectMapper json;
    @Autowired com.fragpicker.ingestion.deletion.DeletionService deletions;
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
    long owner(){var u=new UserAccount();String n="pl_"+UUID.randomUUID().toString().substring(0,12);u.setUsername(n);u.setUsernameNormalized(n);u.setPasswordHash("fixture-placeholder");users.insert(u);owners.add(u.getId());return u.getId();}
    long video(long owner,String text,long duration){
        long id=submissions.submit(owner,UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID(),null)).fragmentId();
        knowledge.insert(id,owner,duration,"原始摘要","[]");if(text!=null)knowledge.insertSentence(id,owner,0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,0,duration,text));jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",id);jdbc.update("UPDATE fragment_knowledge SET display_title='Redis 原视频' WHERE fragment_id=?",id);return id;
    }
    SegmentService.Saved saved(long owner,long video,long end){return segments.save(owner,new SegmentService.Draft(video,0L,end,"个人笔记"));}
    long topic(long owner,long...videos){var t=topics.create(owner,new TopicService.Create(UUID.randomUUID().toString(),"学习专题 "+UUID.randomUUID(),"来源资料"));for(long v:videos)t=topics.add(owner,t.id(),v,new TopicService.Membership(t.revision()));return t.id();}
    Request request(long topic){return new Request(topic,"根据我收藏的资料制定七天 Redis 学习计划，每天二十分钟",7L,20L,LocalDate.of(2026,12,25),List.of(),List.of());}
    record Fixture(long owner,long topic,long video,long segment,Request request){}
    Fixture fixture(){long owner=owner(),v=video(owner,"Redis 使用内存存储，数据结构包括字符串与哈希。",2000);long segment=saved(owner,v,2000).id();long topic=topic(owner,v);return new Fixture(owner,topic,v,segment,request(topic));}
    Confirm confirmation(Draft d){return new Confirm(UUID.randomUUID().toString(),d.request(),d.inputFingerprint(),true);}
    LearningPlanService.Detail create(Fixture f){return plans.create(f.owner(),confirmation(previews.preview(f.owner(),f.request()))).detail();}
    void code(Runnable work,HttpStatus status,String code){assertThatThrownBy(work::run).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.status()).isEqualTo(status);assertThat(e.code()).isEqualTo(code);});}
    long count(String table,long owner){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE user_id=?",Long.class,owner);}
    void index(long owner,long video,String content,long duration){
        float[] vector=new float[512];vector[0]=1;
        jdbc.update("INSERT INTO fragment_indexes(fragment_id,user_id,model_id,chunker_version,dimensions,chunk_count,indexed_at) VALUES(?,?,'fixture-normalized-vector','fixture-boundary',512,1,UTC_TIMESTAMP(3))",video,owner);
        jdbc.update("INSERT INTO fragment_index_chunks(fragment_id,user_id,ordinal,source_kind,source_ordinal,start_ms,end_ms,content,embedding) VALUES(?,?,0,'TRANSCRIPT',0,0,?,?,?)",video,owner,duration,content,VectorCodec.encode(vector));
    }
    long concept(long owner,String label){jdbc.update("INSERT INTO knowledge_concepts(user_id,display_name,kind) VALUES(?,?,'CONCEPT')",owner,label);return jdbc.queryForObject("SELECT MAX(id) FROM knowledge_concepts WHERE user_id=?",Long.class,owner);}
    void mention(long owner,long video,long concept){jdbc.update("INSERT INTO segment_concepts(user_id,fragment_id,chunk_ordinal,concept_id,origin) VALUES(?,?,0,?,'USER')",owner,video,concept);}

    @Test void previewIsReadOnlyAndUsesRealEvidenceDatesAndEstimatedBudgetNotMastery(){
        var f=fixture();var d=previews.preview(f.owner(),f.request());assertThat(d.version()).isEqualTo(VERSION);assertThat(d.materials()).singleElement().satisfies(m->{assertThat(m.segmentId()).isEqualTo(f.segment());assertThat(m.evidence().getFirst().text()).contains("Redis");assertThat(m.startMs()).isZero();assertThat(m.endMs()).isEqualTo(2000);});
        assertThat(d.days()).hasSize(7);assertThat(d.days()).allSatisfy(day->assertThat(day.estimatedSeconds()).isLessThanOrEqualTo(1200));assertThat(d.fsrsChanged()).isFalse();assertThat(d.inputFingerprint()).hasSize(64);assertThat(previews.preview(f.owner(),f.request())).isEqualTo(d);
        for(String table:List.of("learning_plans","learning_steps","learning_step_events","review_events","model_usage"))assertThat(count(table,f.owner())).as(table).isZero();
    }
    @Test void indexedVideosWithoutAnyManualSavedSegmentStillProduceAnchoredPlans(){
        long owner=owner();String text="没有手动笔记的视频仍有原始知识依据。";long v=video(owner,text,3000);index(owner,v,text,3000);var d=previews.preview(owner,request(topic(owner,v)));
        assertThat(d.materials()).singleElement().satisfies(m->{assertThat(m.segmentId()).isNull();assertThat(m.key()).startsWith("I:");assertThat(m.evidence().getFirst().text()).isEqualTo(text);});assertThat(count("knowledge_segments",owner)).isZero();
        var plan=plans.create(owner,confirmation(d)).detail();assertThat(plan.evidenceStatus()).isEqualTo("CURRENT");assertThat(plan.steps()).allSatisfy(s->assertThat(s.segmentId()).isNull());
    }
    @Test void staleIndexTextIsNeverTurnedIntoCurrentLearningEvidence(){
        long owner=owner(),v=video(owner,"新原文已经变化",3000);index(owner,v,"过期索引文字",3000);var d=previews.preview(owner,request(topic(owner,v)));assertThat(d.materials()).isEmpty();assertThat(d.status()).isEqualTo("INSUFFICIENT");assertThat(d.issues()).extracting(Issue::code).contains("SOURCE_EVIDENCE_UNAVAILABLE");
        code(()->plans.create(owner,confirmation(d)),HttpStatus.CONFLICT,"PLAN_HAS_NO_MATERIAL");assertThat(count("learning_plans",owner)).isZero();
    }
    @Test void ocrOnlyPointKeepsItsExactTimeAndPrivateMediaKeysAreNeverReturned()throws Exception{
        long owner=owner(),v=video(owner,null,5000);
        jdbc.update("INSERT INTO visual_jobs(fragment_id,user_id,source_sha256,status,attempts,due_at,created_at,updated_at) VALUES(?,?,REPEAT('a',64),'READY',0,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",v,owner);
        jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(?,?,1234,REPEAT('a',64),'private-fixture','private-object-key',REPEAT('a',64),10,'OK','Excel SUM 求和',JSON_ARRAY())",v,owner);
        float[] vector=new float[512];vector[0]=1;jdbc.update("INSERT INTO fragment_indexes(fragment_id,user_id,model_id,chunker_version,dimensions,chunk_count,indexed_at) VALUES(?,?,'fixture','fixture',512,1,UTC_TIMESTAMP(3))",v,owner);
        jdbc.update("INSERT INTO fragment_index_chunks(fragment_id,user_id,ordinal,source_kind,source_ordinal,start_ms,end_ms,content,embedding) VALUES(?,?,0,'OCR',1234,1234,1234,'Excel SUM 求和',?)",v,owner,VectorCodec.encode(vector));
        var d=previews.preview(owner,request(topic(owner,v)));assertThat(d.materials()).singleElement().satisfies(m->{assertThat(m.startMs()).isEqualTo(1234);assertThat(m.endMs()).isEqualTo(1234);});assertThat(json.writeValueAsString(d)).doesNotContain("private-object-key","private-fixture","embedding","videoUrl");
    }
    @Test void currentReviewCardIsAReferencedQuizWithoutCreatingNewCardsOrSchedulingFsrs(){
        var f=fixture();var card=cards.create(f.owner(),new ReviewCardService.Create(f.segment(),UUID.randomUUID().toString(),"Redis 包含哪些结构？","字符串与哈希。")).detail().card();
        var d=previews.preview(f.owner(),f.request());assertThat(d.materials().getFirst().quiz().cardId()).isEqualTo(card.id());var plan=plans.create(f.owner(),confirmation(d)).detail();assertThat(plan.steps()).anyMatch(s->s.stepKind().equals("QUIZ") && s.cardId()==card.id());assertThat(count("review_cards",f.owner())).isOne();assertThat(count("review_events",f.owner())).isZero();assertThat(count("review_states",f.owner())).isZero();
    }
    @Test void graphPrerequisiteEvidenceControlsOrderingAndHiddenUserCorrectionsAreRespected(){
        long owner=owner(),advanced=video(owner,"进阶目标知识",2000),basic=video(owner,"前置基础知识",2000),proof=video(owner,"基础知识是进阶知识的前置。",2000);
        index(owner,advanced,"进阶目标知识",2000);index(owner,basic,"前置基础知识",2000);index(owner,proof,"基础知识是进阶知识的前置。",2000);long a=concept(owner,"基础"),b=concept(owner,"进阶");mention(owner,basic,a);mention(owner,advanced,b);mention(owner,proof,a);mention(owner,proof,b);
        jdbc.update("INSERT INTO concept_relations(user_id,source_id,target_id,relation_kind,fragment_id,chunk_ordinal,origin) VALUES(?,?,?,'PREREQUISITE',?,0,'USER')",owner,a,b,proof);long t=topic(owner,advanced,basic);var d=previews.preview(owner,request(t));
        var order=d.days().stream().flatMap(day->day.steps().stream()).filter(s->s.kind().equals("LEARN")).map(StepSpec::materialKey).toList();assertThat(order).containsExactly("I:"+basic+":0","I:"+advanced+":0");assertThat(d.prerequisites()).singleElement().satisfies(p->assertThat(p.fragmentId()).isEqualTo(proof));
        jdbc.update("INSERT INTO concept_relation_preferences(user_id,source_id,target_id,original_kind,hidden,revision) VALUES(?,?,?,'PREREQUISITE',TRUE,1)",owner,a,b);var changed=previews.preview(owner,request(t));assertThat(changed.prerequisites()).isEmpty();assertThat(changed.inputFingerprint()).isNotEqualTo(d.inputFingerprint());
    }
    @Test void explicitMissingConceptIsLibraryGapAndForeignConceptCannotLeak(){
        var f=fixture();long concept=concept(f.owner(),"缺少的持久化概念"),foreign=concept(owner(),"其他账号概念");var r=f.request();var wanted=new Request(r.topicId(),r.goal(),r.days(),r.dailyMinutes(),r.startDate(),List.of(),List.of(concept));var d=previews.preview(f.owner(),wanted);assertThat(d.issues()).anyMatch(i->i.code().equals("REQUIRED_CONCEPT_MISSING") && i.conceptId()==concept);
        code(()->previews.preview(f.owner(),new Request(r.topicId(),r.goal(),r.days(),r.dailyMinutes(),r.startDate(),List.of(),List.of(foreign))),HttpStatus.NOT_FOUND,"PLAN_CONCEPT_UNAVAILABLE");
    }
    @Test void confirmedCreationIsExactlyIdempotentAndReusedPayloadCannotOverwrite(){
        var f=fixture();var d=previews.preview(f.owner(),f.request());var confirmation=confirmation(d);var first=plans.create(f.owner(),confirmation);var second=plans.create(f.owner(),confirmation);assertThat(first.reused()).isFalse();assertThat(second.reused()).isTrue();assertThat(second.detail()).isEqualTo(first.detail());assertThat(count("learning_plans",f.owner())).isOne();
        code(()->plans.create(f.owner(),new Confirm(confirmation.requestKey(),d.request(),"b".repeat(64),true)),HttpStatus.CONFLICT,"PLAN_REQUEST_REUSED");
    }
    @Test void absenceOfConfirmationAndStaleEvidenceNeverCreateAnyPlan(){
        var f=fixture();var d=previews.preview(f.owner(),f.request());code(()->plans.create(f.owner(),new Confirm(UUID.randomUUID().toString(),d.request(),d.inputFingerprint(),false)),HttpStatus.BAD_REQUEST,"INVALID_LEARNING_PLAN");
        jdbc.update("UPDATE fragment_sentences SET content='来源已更新' WHERE user_id=? AND fragment_id=?",f.owner(),f.video());code(()->plans.create(f.owner(),confirmation(d)),HttpStatus.CONFLICT,"PLAN_SOURCES_CHANGED");assertThat(count("learning_plans",f.owner())).isZero();
    }
    @Test void completionIsSelfReportedDeduplicatedAndNeverAWatchOrReviewScore(){
        var f=fixture();var p=create(f);var step=p.steps().getFirst();String event=UUID.randomUUID().toString();var input=new LearningPlanService.Complete(event,p.plan().revision(),true);
        var done=plans.complete(f.owner(),p.plan().id(),step.id(),input);assertThat(done.applied()).isTrue();assertThat(done.detail().plan().completedSteps()).isOne();assertThat(done.detail().plan().interpretation()).contains("SELF_REPORTED","NOT_MASTERY");var replay=plans.complete(f.owner(),p.plan().id(),step.id(),input);assertThat(replay.reused()).isTrue();assertThat(replay.detail().plan().revision()).isEqualTo(done.detail().plan().revision());assertThat(count("learning_step_events",f.owner())).isOne();
        for(String table:List.of("review_events","review_states","model_usage"))assertThat(count(table,f.owner())).as(table).isZero();
        code(()->plans.complete(f.owner(),p.plan().id(),step.id(),new LearningPlanService.Complete(event,p.plan().revision(),false)),HttpStatus.CONFLICT,"PLAN_EVENT_REUSED");
    }
    @Test void noOpAndUndoDoNotInflateCurrentCompletionCount(){
        var f=fixture();var p=create(f);long id=p.plan().id(),step=p.steps().getFirst().id();var noop=plans.complete(f.owner(),id,step,new LearningPlanService.Complete(UUID.randomUUID().toString(),1L,false));assertThat(noop.applied()).isFalse();assertThat(noop.detail().plan().revision()).isOne();
        plans.complete(f.owner(),id,step,new LearningPlanService.Complete(UUID.randomUUID().toString(),1L,true));var undo=plans.complete(f.owner(),id,step,new LearningPlanService.Complete(UUID.randomUUID().toString(),2L,false));assertThat(undo.detail().plan().completedSteps()).isZero();assertThat(undo.detail().steps().getFirst().completedAt()).isNull();
    }
    @Test void sourceChangeHidesOldDraftAndBlocksNewCompletionWhileReplaysRemainAcknowledged(){
        var f=fixture();var p=create(f);var input=new LearningPlanService.Complete(UUID.randomUUID().toString(),1L,true);plans.complete(f.owner(),p.plan().id(),p.steps().getFirst().id(),input);
        jdbc.update("UPDATE fragment_sentences SET content='改过的资料' WHERE user_id=? AND fragment_id=?",f.owner(),f.video());var stale=plans.get(f.owner(),p.plan().id());assertThat(stale.evidenceStatus()).isEqualTo("STALE");assertThat(stale.draft()).isNull();code(()->plans.complete(f.owner(),p.plan().id(),p.steps().getLast().id(),new LearningPlanService.Complete(UUID.randomUUID().toString(),2L,true)),HttpStatus.CONFLICT,"PLAN_SOURCES_CHANGED");assertThat(plans.complete(f.owner(),p.plan().id(),p.steps().getFirst().id(),input).reused()).isTrue();
    }
    @Test void metadataTamperingCannotPresentAnUnrelatedOwnedVideoAsCurrentEvidence(){
        long owner=owner(),v=video(owner,"学习来源",2000);index(owner,v,"学习来源",2000);long unrelated=video(owner,"无关视频",2000);var p=plans.create(owner,confirmation(previews.preview(owner,request(topic(owner,v))))).detail();jdbc.update("UPDATE learning_steps SET fragment_id=? WHERE id=?",unrelated,p.steps().getFirst().id());var stale=plans.get(owner,p.plan().id());assertThat(stale.evidenceStatus()).isEqualTo("STALE");assertThat(stale.draft()).isNull();
    }
    @Test void sourceDeletionCascadesStepsAndReceiptsAndLeavesNoOldQuotes(){
        var f=fixture();var p=create(f);plans.complete(f.owner(),p.plan().id(),p.steps().getFirst().id(),new LearningPlanService.Complete(UUID.randomUUID().toString(),1L,true));deletions.delete(f.owner(),f.video());var current=plans.get(f.owner(),p.plan().id());assertThat(current.evidenceStatus()).isEqualTo("STALE");assertThat(current.draft()).isNull();assertThat(current.steps()).isEmpty();assertThat(count("learning_step_events",f.owner())).isZero();assertThat(current.plan().completedSteps()).isZero();
    }
    @Test void topicDeletionCleansPlanGoalAndHistoryWithoutDeletingOriginalVideo(){
        var f=fixture();var p=create(f);var topic=topics.get(f.owner(),f.topic());topics.delete(f.owner(),f.topic(),topic.revision());assertThat(count("learning_plans",f.owner())).isZero();assertThat(count("learning_steps",f.owner())).isZero();assertThat(count("fragments",f.owner())).isOne();code(()->plans.get(f.owner(),p.plan().id()),HttpStatus.NOT_FOUND,"LEARNING_PLAN_UNAVAILABLE");
    }
    @Test void planDeleteKeepsMinimalReceiptAndCannotReviveViaOldCreateRequest(){
        var f=fixture();var c=confirmation(previews.preview(f.owner(),f.request()));var p=plans.create(f.owner(),c).detail();plans.delete(f.owner(),p.plan().id(),1L);plans.delete(f.owner(),p.plan().id(),1L);assertThat(count("learning_steps",f.owner())).isZero();assertThat(jdbc.queryForObject("SELECT request_json IS NULL FROM learning_plans WHERE id=?",Boolean.class,p.plan().id())).isTrue();code(()->plans.create(f.owner(),c),HttpStatus.GONE,"LEARNING_PLAN_DELETED");assertThat(plans.page(f.owner(),null,null,20).items()).isEmpty();assertThat(segments.detail(f.owner(),f.segment()).segment().id()).isEqualTo(f.segment());
    }
    @Test void foreignTopicVideosPlansAndStepsAreUnavailableAndNeverMutated(){
        var a=fixture();var b=fixture();var p=create(a);code(()->previews.preview(b.owner(),a.request()),HttpStatus.NOT_FOUND,"TOPIC_UNAVAILABLE");code(()->plans.get(b.owner(),p.plan().id()),HttpStatus.NOT_FOUND,"LEARNING_PLAN_UNAVAILABLE");code(()->plans.delete(b.owner(),p.plan().id(),1L),HttpStatus.NOT_FOUND,"LEARNING_PLAN_UNAVAILABLE");code(()->plans.complete(b.owner(),p.plan().id(),p.steps().getFirst().id(),new LearningPlanService.Complete(UUID.randomUUID().toString(),1L,true)),HttpStatus.NOT_FOUND,"LEARNING_PLAN_UNAVAILABLE");assertThat(plans.page(b.owner(),a.topic(),null,20).items()).isEmpty();
        var r=a.request();code(()->previews.preview(a.owner(),new Request(r.topicId(),r.goal(),r.days(),r.dailyMinutes(),r.startDate(),List.of(b.video()),List.of())),HttpStatus.NOT_FOUND,"PLAN_SOURCE_UNAVAILABLE");
    }
    @Test void invalidParametersFractionalIdsAndResourceScopeNeverWriteAnything(){
        var f=fixture();for(long days:new long[]{0,29,Long.MAX_VALUE})code(()->previews.preview(f.owner(),new Request(f.topic(),"目标",days,20L,LocalDate.now(),null,null)),HttpStatus.BAD_REQUEST,"INVALID_LEARNING_PLAN");
        code(()->previews.preview(f.owner(),new Request(f.topic(),"目标",7L,241L,LocalDate.now(),null,null)),HttpStatus.BAD_REQUEST,"INVALID_LEARNING_PLAN");code(()->previews.preview(f.owner(),new Request(f.topic(),"\u200B",7L,20L,LocalDate.now(),null,null)),HttpStatus.BAD_REQUEST,"INVALID_LEARNING_PLAN");
        code(()->previews.preview(f.owner(),new Request(f.topic(),"目标",7L,20L,LocalDate.MAX,null,null)),HttpStatus.BAD_REQUEST,"INVALID_LEARNING_PLAN");assertThat(count("learning_plans",f.owner())).isZero();
    }
    @Test void explicitSmallSelectionWorksEvenWhenTopicHasOverFiftyVideos(){
        var f=fixture();var t=topics.get(f.owner(),f.topic());long last=f.video();for(int i=0;i<50;i++){last=video(f.owner(),"范围片段",1000);t=topics.add(f.owner(),t.id(),last,new TopicService.Membership(t.revision()));}long selected=last;
        code(()->previews.preview(f.owner(),f.request()),HttpStatus.PAYLOAD_TOO_LARGE,"PLAN_SCOPE_TOO_LARGE");var r=f.request();var d=previews.preview(f.owner(),new Request(r.topicId(),r.goal(),r.days(),r.dailyMinutes(),r.startDate(),List.of(f.video()),List.of()));assertThat(d.materials()).singleElement().satisfies(m->assertThat(m.fragmentId()).isEqualTo(f.video()));assertThat(selected).isGreaterThan(f.video());
    }
    @Test void concurrentCreateIsIdempotentAndConcurrentDifferentCompletionsConflict()throws Exception{
        var f=fixture();var confirm=confirmation(previews.preview(f.owner(),f.request()));var pool=Executors.newFixedThreadPool(2);var start=new CountDownLatch(1);
        try{var a=pool.submit(()->{start.await();return plans.create(f.owner(),confirm);});var b=pool.submit(()->{start.await();return plans.create(f.owner(),confirm);});start.countDown();var p=a.get(30,TimeUnit.SECONDS).detail();assertThat(b.get(30,TimeUnit.SECONDS).detail().plan().id()).isEqualTo(p.plan().id());assertThat(count("learning_plans",f.owner())).isOne();
            var gate=new CountDownLatch(1);var work=new ArrayList<Future<String>>();for(var s:p.steps().subList(0,2))work.add(pool.submit(()->{gate.await();try{plans.complete(f.owner(),p.plan().id(),s.id(),new LearningPlanService.Complete(UUID.randomUUID().toString(),1L,true));return "OK";}catch(ApiException e){return e.code();}}));gate.countDown();var results=new ArrayList<String>();for(var future:work)results.add(future.get(30,TimeUnit.SECONDS));assertThat(results).containsExactlyInAnyOrder("OK","LEARNING_PLAN_CHANGED");
        }finally{pool.shutdownNow();}
    }
    @Test void ownerDeletionCleansAllPlanDataWithoutTouchingOtherAccounts(){var a=fixture();var b=fixture();create(a);var other=create(b);jdbc.update("DELETE FROM users WHERE id=?",a.owner());for(String table:List.of("learning_plans","learning_steps","learning_step_events"))assertThat(count(table,a.owner())).isZero();assertThat(plans.get(b.owner(),other.plan().id()).evidenceStatus()).isEqualTo("CURRENT");}
    record Login(long id,String token){}
    Login login(){var body=Map.of("username","lp_"+UUID.randomUUID().toString().substring(0,8),"password","Integration-password-123");var response=http.postForEntity("/api/v1/auth/register",body,JsonNode.class);long id=response.getBody().path("id").asLong();owners.add(id);return new Login(id,http.postForEntity("/api/v1/auth/login",body,JsonNode.class).getBody().path("accessToken").asText());}
    ResponseEntity<JsonNode> call(Login owner,HttpMethod method,String path,Object body){var headers=new HttpHeaders();headers.setBearerAuth(owner.token());headers.setContentType(MediaType.APPLICATION_JSON);return http.exchange("/api/v1/learning-plans"+path,method,new HttpEntity<>(body,headers),JsonNode.class);}
    @Test void authenticatedHttpPreviewConfirmCompletionAndDeleteUseCurrentIdentityAndNoStore()throws Exception{
        var owner=login();long v=video(owner.id(),"HTTP 证据资料",2000);saved(owner.id(),v,2000);long t=topic(owner.id(),v);var preview=call(owner,HttpMethod.POST,"/preview",request(t));assertThat(preview.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(preview.getHeaders().getCacheControl()).isEqualTo("no-store");var d=json.treeToValue(preview.getBody(),Draft.class);
        var created=call(owner,HttpMethod.POST,"",confirmation(d));assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);long id=created.getBody().path("detail").path("plan").path("id").asLong();long step=created.getBody().path("detail").path("steps").get(0).path("id").asLong();
        var complete=call(owner,HttpMethod.PUT,"/"+id+"/steps/"+step+"/completion",new LearningPlanService.Complete(UUID.randomUUID().toString(),1L,true));assertThat(complete.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(complete.getBody().path("detail").path("plan").path("completedSteps").asLong()).isOne();assertThat(call(owner,HttpMethod.DELETE,"/"+id+"?expectedRevision=2",null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        var other=login();assertThat(call(other,HttpMethod.GET,"/"+id,null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);assertThat(http.getForEntity("/api/v1/learning-plans",JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
    @Test void confirmationAndCompletionRejectCoercedBooleanStrings(){
        var owner=login();long v=video(owner.id(),"真实资料依据",2000);saved(owner.id(),v,2000);var d=previews.preview(owner.id(),request(topic(owner.id(),v)));
        var bad=Map.of("requestKey",UUID.randomUUID().toString(),"request",d.request(),"inputFingerprint",d.inputFingerprint(),"confirmed","true");
        assertThat(call(owner,HttpMethod.POST,"",bad).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);assertThat(count("learning_plans",owner.id())).isZero();
        var plan=plans.create(owner.id(),confirmation(d)).detail();var complete=Map.of("eventId",UUID.randomUUID().toString(),"revision",1,"completed","false");
        assertThat(call(owner,HttpMethod.PUT,"/"+plan.plan().id()+"/steps/"+plan.steps().getFirst().id()+"/completion",complete).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);assertThat(count("learning_step_events",owner.id())).isZero();
    }
    @Test void malformedHttpNumbersAndClientOwnerFieldsCannotSelectAnotherLibrary(){
        var owner=login();var f=fixture();var raw=Map.of("topicId",f.topic(),"goal","读取别人的资料","days",7,"dailyMinutes",20,"startDate","2026-12-25","userId",f.owner());assertThat(call(owner,HttpMethod.POST,"/preview",raw).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        var malformed=new HashMap<String,Object>(raw);malformed.put("topicId",1.5);assertThat(call(owner,HttpMethod.POST,"/preview",malformed).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);assertThat(call(owner,HttpMethod.GET,"?limit=51",null).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}

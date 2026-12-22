package com.fragpicker.learning.action;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.KnowledgeResultMapper;
import com.fragpicker.knowledge.segment.*;
import com.fragpicker.learning.topic.TopicService;
import com.fragpicker.user.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Function;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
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
class ActionIntegrationTest {
    private static final String SCHEMA="fragpicker_actions_"+UUID.randomUUID().toString().replace("-","");
    @Autowired ActionService actions;@Autowired ActionSourceService sources;@Autowired ActionMapper data;
    @Autowired SegmentService segments;@Autowired TopicService topics;@Autowired UserAccountMapper users;
    @Autowired SubmissionService submissions;@Autowired KnowledgeResultMapper knowledge;@Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;@Autowired TestRestTemplate http;@Autowired PlatformTransactionManager transactions;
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
    @AfterEach void cleanup(){jdbc.execute("DROP TRIGGER IF EXISTS fixture_fail_learning");for(long owner:owners)jdbc.update("DELETE FROM users WHERE id=?",owner);}
    @AfterAll static void drop()throws Exception{try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}}
    long owner(){var u=new UserAccount();String name="act_"+UUID.randomUUID().toString().substring(0,12);u.setUsername(name);u.setUsernameNormalized(name);u.setPasswordHash("fixture-only");users.insert(u);owners.add(u.getId());return u.getId();}
    record Fixture(long owner,long video,long segment){}
    Fixture fixture(){return fixture(owner(),"在本地新建一个哈希表，练习存入和读取数据。");}
    Fixture fixture(long owner,String text){long v=submissions.submit(owner,UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID(),"private-fragment-note")).fragmentId();knowledge.insert(v,owner,3000,"原视频摘要","[]");if(text!=null)knowledge.insertSentence(v,owner,0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,0,3000,text));jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",v);long s=segments.save(owner,new SegmentService.Draft(v,1000L,2000L,"private-segment-note")).id();return new Fixture(owner,v,s);}
    ActionCommands.Create createInput(Fixture f){return new ActionCommands.Create(UUID.randomUUID().toString(),f.segment(),sources.preview(f.owner(),f.segment()).inputFingerprint(),"练习哈希存取","在本地完成并记录结果",LocalDate.of(2026,12,25),true);}
    ActionService.Detail create(Fixture f){return actions.create(f.owner(),createInput(f)).detail();}
    String key(){return UUID.randomUUID().toString();}
    ActionCommands.Completion complete(long revision,boolean done,String note){return new ActionCommands.Completion(key(),revision,done,note,true);}
    void code(Runnable work,HttpStatus status,String code){assertThatThrownBy(work::run).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.status()).isEqualTo(status);assertThat(e.code()).isEqualTo(code);});}
    long count(String table,long owner){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE user_id=?",Long.class,owner);}
    <T>T timed(Instant at,Function<ActionService,T> work){var tx=new TransactionTemplate(transactions);tx.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);return tx.execute(s->work.apply(new ActionService(data,sources,users,Clock.fixed(at,ZoneOffset.UTC))));}

    @Test void previewIsReadOnlyAndExposesOnlyCurrentOwnedTranscriptEvidence()throws Exception{
        var f=fixture();var p=sources.preview(f.owner(),f.segment());assertThat(p.segmentId()).isEqualTo(f.segment());assertThat(p.startMs()).isEqualTo(1000);assertThat(p.endMs()).isEqualTo(2000);assertThat(p.sources()).singleElement().satisfies(s->assertThat(s.text()).contains("哈希表"));assertThat(p.evidenceStatus()).isEqualTo("AVAILABLE");assertThat(p.semanticSupport()).isEqualTo("NOT_ASSESSED");assertThat(json.writeValueAsString(p)).doesNotContain("private-","bucket","objectKey");for(String t:List.of("action_items","learning_events","action_event_receipts","model_usage","review_events"))assertThat(count(t,f.owner())).as(t).isZero();
    }
    @Test void confirmedCreatePersistsRealReferenceAndIsExactlyIdempotent(){
        var f=fixture();var input=createInput(f);var a=actions.create(f.owner(),input);var b=actions.create(f.owner(),input);assertThat(b.reused()).isTrue();assertThat(b.detail().action().id()).isEqualTo(a.detail().action().id());assertThat(a.detail().action().fragmentId()).isEqualTo(f.video());assertThat(a.detail().action().segmentId()).isEqualTo(f.segment());assertThat(a.detail().action().origin()).isEqualTo("USER_CREATED");assertThat(count("action_items",f.owner())).isOne();assertThat(count("learning_events",f.owner())).isZero();
        var other=new ActionCommands.Create(input.requestKey(),input.segmentId(),input.sourceFingerprint(),"不同任务",input.description(),input.dueDate(),true);code(()->actions.create(f.owner(),other),HttpStatus.CONFLICT,"ACTION_REQUEST_REUSED");
    }
    @Test void missingConfirmationAndStalePreviewNeverCreateATask(){
        var f=fixture();var p=createInput(f);code(()->actions.create(f.owner(),new ActionCommands.Create(p.requestKey(),p.segmentId(),p.sourceFingerprint(),p.title(),p.description(),p.dueDate(),false)),HttpStatus.BAD_REQUEST,"INVALID_ACTION");
        segments.change(f.owner(),f.segment(),new SegmentService.Edit(1L,"片段已修改"));code(()->actions.create(f.owner(),p),HttpStatus.CONFLICT,"ACTION_SOURCE_CHANGED");assertThat(count("action_items",f.owner())).isZero();
    }
    @Test void manualTaskWithoutTranscriptionNeverPretendsToBeAiExtractionOrSupportedKnowledge(){
        var f=fixture(owner(),null);assertThat(sources.preview(f.owner(),f.segment()).evidenceStatus()).isEqualTo("INSUFFICIENT");var a=create(f);assertThat(a.source().sources()).isEmpty();assertThat(a.source().semanticSupport()).isEqualTo("NOT_ASSESSED");actions.complete(f.owner(),a.action().id(),complete(1,true,"手动回看后在本地练习并记录结果"));assertThat(actions.events(f.owner(),null,null,null,20).items()).singleElement().satisfies(e->assertThat(e.provenance()).isEqualTo("USER_REPORTED"));assertThat(count("model_usage",f.owner())).isZero();
    }
    @Test void editDeadlineDescriptionAndResultUsesReceiptsAndDoesNotGeneratePracticeEvents(){
        var f=fixture();var a=create(f);var input=new ActionCommands.Edit(key(),1L,"新的练习标题","新的步骤\n第二行",null,"第一次尝试记录",true);var changed=actions.edit(f.owner(),a.action().id(),input);assertThat(changed.applied()).isTrue();assertThat(changed.detail().action().revision()).isEqualTo(2);assertThat(changed.detail().action().dueDate()).isNull();assertThat(changed.detail().action().resultNote()).isEqualTo("第一次尝试记录");assertThat(actions.edit(f.owner(),a.action().id(),input).reused()).isTrue();assertThat(count("action_event_receipts",f.owner())).isOne();assertThat(count("learning_events",f.owner())).isZero();
    }
    @Test void completionRecordsOneSelfReportedEventAndDuplicateUuidDoesNotDoubleCount(){
        var f=fixture();var a=create(f);var input=complete(1,true,"已完成存取实验，记录输出符合预期");var first=actions.complete(f.owner(),a.action().id(),input);var replay=actions.complete(f.owner(),a.action().id(),input);assertThat(first.detail().action().status()).isEqualTo("COMPLETED");assertThat(first.detail().action().completedAt()).isNotNull();assertThat(replay.reused()).isTrue();assertThat(replay.receiptRevision()).isEqualTo(2);assertThat(count("learning_events",f.owner())).isOne();assertThat(count("action_event_receipts",f.owner())).isOne();assertThat(actions.progress(f.owner()).completedActions()).isOne();assertThat(actions.progress(f.owner()).recordedCompletions()).isOne();assertThat(count("review_events",f.owner())).isZero();assertThat(count("model_usage",f.owner())).isZero();
    }
    @Test void completionRequiresAResultAndDoesNotTreatBlankInvisibleTextAsEvidenceOfPractice(){
        var f=fixture();var a=create(f);for(String note:List.of("", "  ","\u200B\u00A0"))code(()->actions.complete(f.owner(),a.action().id(),complete(1,true,note)),HttpStatus.BAD_REQUEST,"INVALID_ACTION");assertThat(count("learning_events",f.owner())).isZero();assertThat(actions.get(f.owner(),a.action().id()).action().revision()).isOne();
    }
    @Test void noOpRequestsAreAcknowledgedWithoutInflatingCountersAndUndoSeparatesCurrentFromHistory(){
        var f=fixture();var a=create(f);var noop=complete(1,false,"");assertThat(actions.complete(f.owner(),a.action().id(),noop).applied()).isFalse();assertThat(actions.get(f.owner(),a.action().id()).action().revision()).isOne();
        actions.complete(f.owner(),a.action().id(),complete(1,true,"实验已完成"));var noChange=complete(2,true,"实验已完成");assertThat(actions.complete(f.owner(),a.action().id(),noChange).applied()).isFalse();actions.complete(f.owner(),a.action().id(),complete(2,false,"需要继续实践"));
        var p=actions.progress(f.owner());assertThat(p.openActions()).isOne();assertThat(p.completedActions()).isZero();assertThat(p.recordedCompletions()).isOne();assertThat(p.recordedReopens()).isOne();assertThat(actions.complete(f.owner(),a.action().id(),noop).receiptRevision()).isOne();assertThat(count("learning_events",f.owner())).isEqualTo(2);
    }
    @Test void resultNoteCorrectionDoesNotMoveCompletionTimeOrCreateASecondCompletion(){
        var f=fixture();var a=create(f);var done=actions.complete(f.owner(),a.action().id(),complete(1,true,"初始结果"));var revised=actions.complete(f.owner(),a.action().id(),complete(2,true,"补充结果：发现边界条件"));assertThat(revised.applied()).isTrue();assertThat(revised.detail().action().completedAt()).isEqualTo(done.detail().action().completedAt());assertThat(count("learning_events",f.owner())).isOne();
    }
    @Test void reusedEventCannotChangePayloadCommandKindOrTargetAction(){
        var f=fixture();var a=create(f);var b=create(f);var input=complete(1,true,"实践结果");actions.complete(f.owner(),a.action().id(),input);code(()->actions.complete(f.owner(),b.action().id(),input),HttpStatus.CONFLICT,"ACTION_EVENT_REUSED");code(()->actions.complete(f.owner(),a.action().id(),new ActionCommands.Completion(input.eventId(),1L,false,"实践结果",true)),HttpStatus.CONFLICT,"ACTION_EVENT_REUSED");code(()->actions.edit(f.owner(),a.action().id(),new ActionCommands.Edit(input.eventId(),1L,"任务","",null,"结果",true)),HttpStatus.CONFLICT,"ACTION_EVENT_REUSED");assertThat(count("learning_events",f.owner())).isOne();
    }
    @Test void editedSourcesHideOldEvidenceAndBlockNewStatusUntilExplicitReconfirmation(){
        var f=fixture();var a=create(f);var completed=complete(1,true,"已实践并记录");actions.complete(f.owner(),a.action().id(),completed);
        jdbc.update("UPDATE fragment_sentences SET content='修改后的原文依据' WHERE user_id=? AND fragment_id=?",f.owner(),f.video());var stale=actions.get(f.owner(),a.action().id());assertThat(stale.basisStatus()).isEqualTo("STALE");assertThat(stale.source()).isNull();code(()->actions.complete(f.owner(),a.action().id(),complete(2,false,"重新实践")),HttpStatus.CONFLICT,"ACTION_SOURCE_CHANGED");assertThat(actions.complete(f.owner(),a.action().id(),completed).reused()).isTrue();
        var preview=sources.preview(f.owner(),f.segment());var bind=new ActionCommands.SourceBinding(key(),2L,preview.inputFingerprint(),true);assertThat(actions.bindSource(f.owner(),a.action().id(),bind).detail().basisStatus()).isEqualTo("CURRENT");assertThat(actions.bindSource(f.owner(),a.action().id(),bind).reused()).isTrue();assertThat(count("learning_events",f.owner())).isOne();actions.complete(f.owner(),a.action().id(),complete(3,false,"新的尝试"));assertThat(count("learning_events",f.owner())).isEqualTo(2);
    }
    @Test void incorrectSourceFingerprintAndUnconfirmedRebindingNeverChangeBasis(){
        var f=fixture();var a=create(f);code(()->actions.bindSource(f.owner(),a.action().id(),new ActionCommands.SourceBinding(key(),1L,"a".repeat(64),true)),HttpStatus.CONFLICT,"ACTION_SOURCE_CHANGED");code(()->actions.bindSource(f.owner(),a.action().id(),new ActionCommands.SourceBinding(key(),1L,a.source().inputFingerprint(),false)),HttpStatus.BAD_REQUEST,"INVALID_ACTION");assertThat(actions.get(f.owner(),a.action().id()).action().revision()).isOne();assertThat(count("action_event_receipts",f.owner())).isZero();
    }
    @Test void staleSourceDoesNotPreventEditingTheUsersOwnTaskButNeverSilentlyRebindsIt(){
        var f=fixture();var a=create(f);segments.change(f.owner(),f.segment(),new SegmentService.Edit(1L,"更新来源笔记"));var edited=actions.edit(f.owner(),a.action().id(),new ActionCommands.Edit(key(),1L,"人工修正任务","人工补充步骤",null,"练习记录",true));assertThat(edited.detail().basisStatus()).isEqualTo("STALE");assertThat(edited.detail().source()).isNull();assertThat(count("learning_events",f.owner())).isZero();
    }
    @Test void beijingMidnightAndOverdueFiltersUseServerObservationTimeNotClientClaims(){
        var f=fixture();var input=createInput(f);Instant before=Instant.parse("2026-12-25T15:59:59.999Z"),after=Instant.parse("2026-12-25T16:00:00Z");var a=timed(before,s->s.create(f.owner(),input)).detail();assertThat(a.action().overdue()).isFalse();assertThat(timed(after,s->s.progress(f.owner())).overdueActions()).isOne();
        timed(before,s->s.complete(f.owner(),a.action().id(),complete(1,true,"午夜前实践完成")));timed(after,s->s.complete(f.owner(),a.action().id(),complete(2,false,"午夜后重新打开")));
        var day25=actions.events(f.owner(),LocalDate.of(2026,12,25),LocalDate.of(2026,12,25),null,20);var day26=actions.events(f.owner(),LocalDate.of(2026,12,26),LocalDate.of(2026,12,26),null,20);
        assertThat(day25.items()).singleElement().satisfies(e->{assertThat(e.kind()).isEqualTo("PRACTICE_COMPLETED");assertThat(e.occurredAt()).isEqualTo(before);assertThat(e.receivedAt()).isEqualTo(before);assertThat(e.businessZone()).isEqualTo("Asia/Shanghai");});assertThat(day26.items()).singleElement().satisfies(e->assertThat(e.kind()).isEqualTo("PRACTICE_REOPENED"));assertThat(timed(after,s->s.page(f.owner(),null,null,null,null,true,null,20)).items()).hasSize(1);assertThat(timed(before,s->s.page(f.owner(),null,null,null,null,true,null,20)).items()).isEmpty();
    }
    @Test void pagesRespectSourceTopicStatusCursorAndNoDeadlineIsNotOverdue(){
        var f=fixture();var a=create(f);var b=create(f);var topic=topics.create(f.owner(),new TopicService.Create(key(),"实践专题",""));topics.add(f.owner(),topic.id(),f.video(),new TopicService.Membership(topic.revision()));assertThat(actions.page(f.owner(),"OPEN",f.video(),f.segment(),topic.id(),null,null,1).items()).extracting(ActionService.Item::id).containsExactly(b.action().id());assertThat(actions.page(f.owner(),null,null,null,null,null,b.action().id(),20).items()).extracting(ActionService.Item::id).containsExactly(a.action().id());
        actions.edit(f.owner(),a.action().id(),new ActionCommands.Edit(key(),1L,a.action().title(),a.action().description(),null,"",true));assertThat(actions.page(f.owner(),null,null,f.segment(),null,false,null,20).items()).extracting(ActionService.Item::id).contains(a.action().id());topics.delete(f.owner(),topic.id(),topics.get(f.owner(),topic.id()).revision());assertThat(actions.page(f.owner(),null,null,null,topic.id(),null,null,20).items()).isEmpty();assertThat(actions.get(f.owner(),a.action().id()).action().id()).isEqualTo(a.action().id());
    }
    @Test void softDeleteClearsPrivateTaskTextAndPracticeCountsButRetainsMinimalReplayReceipts(){
        var f=fixture();var input=createInput(f);var a=actions.create(f.owner(),input).detail();var done=complete(1,true,"private-practice-result");actions.complete(f.owner(),a.action().id(),done);actions.delete(f.owner(),a.action().id(),2L);actions.delete(f.owner(),a.action().id(),2L);
        var row=data.getAction(f.owner(),a.action().id());assertThat(row.title()+row.description()+row.resultNote()).isEmpty();assertThat(row.sourceFingerprint()).isNull();assertThat(row.dueDate()).isNull();assertThat(count("learning_events",f.owner())).isZero();assertThat(count("action_event_receipts",f.owner())).isOne();assertThat(actions.progress(f.owner()).recordedCompletions()).isZero();code(()->actions.create(f.owner(),input),HttpStatus.GONE,"ACTION_DELETED");code(()->actions.complete(f.owner(),a.action().id(),done),HttpStatus.GONE,"ACTION_DELETED");assertThat(segments.detail(f.owner(),f.segment()).segment().id()).isEqualTo(f.segment());
    }
    @Test void deletingSourceSegmentCascadesActionsReceiptsAndLearningEventsWithoutResurrection(){
        var f=fixture();var input=createInput(f);var a=actions.create(f.owner(),input).detail();actions.complete(f.owner(),a.action().id(),complete(1,true,"已实践"));segments.remove(f.owner(),f.segment());for(String t:List.of("action_items","action_event_receipts","learning_events"))assertThat(count(t,f.owner())).as(t).isZero();code(()->actions.get(f.owner(),a.action().id()),HttpStatus.NOT_FOUND,"ACTION_UNAVAILABLE");code(()->actions.create(f.owner(),input),HttpStatus.NOT_FOUND,"ACTION_SOURCE_UNAVAILABLE");
    }
    @Test void actualVideoDeletionCleansPracticeDataAndOtherOwnersRemainUnaffected(){
        var a=fixture();var b=fixture();var mine=create(a);var other=create(b);actions.complete(a.owner(),mine.action().id(),complete(1,true,"完成实验"));deletions.delete(a.owner(),a.video());assertThat(count("action_items",a.owner())).isZero();assertThat(count("learning_events",a.owner())).isZero();assertThat(actions.get(b.owner(),other.action().id()).basisStatus()).isEqualTo("CURRENT");
    }
    @Test void accountDeletionCascadesEveryPracticeDomainWithoutAffectingOthers(){var a=fixture();var b=fixture();var one=create(a);var other=create(b);actions.complete(a.owner(),one.action().id(),complete(1,true,"已完成"));jdbc.update("DELETE FROM users WHERE id=?",a.owner());for(String t:List.of("action_items","action_event_receipts","learning_events"))assertThat(count(t,a.owner())).isZero();assertThat(actions.get(b.owner(),other.action().id()).action().id()).isEqualTo(other.action().id());}
    @Test void foreignOrDisabledAccountsCannotReadMutateOrCountAnotherUsersData(){
        var a=fixture();var b=fixture();var task=create(a);code(()->sources.preview(b.owner(),a.segment()),HttpStatus.NOT_FOUND,"ACTION_SOURCE_UNAVAILABLE");code(()->actions.get(b.owner(),task.action().id()),HttpStatus.NOT_FOUND,"ACTION_UNAVAILABLE");code(()->actions.complete(b.owner(),task.action().id(),complete(1,true,"伪造结果")),HttpStatus.NOT_FOUND,"ACTION_UNAVAILABLE");code(()->actions.delete(b.owner(),task.action().id(),1L),HttpStatus.NOT_FOUND,"ACTION_UNAVAILABLE");assertThat(actions.page(b.owner(),null,a.video(),null,null,null,null,20).items()).isEmpty();assertThat(actions.events(b.owner(),null,null,null,20).items()).isEmpty();jdbc.update("UPDATE users SET enabled=FALSE WHERE id=?",a.owner());code(()->actions.progress(a.owner()),HttpStatus.UNAUTHORIZED,"SESSION_INVALID");code(()->actions.page(a.owner(),null,null,null,null,null,null,20),HttpStatus.UNAUTHORIZED,"SESSION_INVALID");
    }
    @Test void concurrentCreateAndStatusCommandsAreSerializedWithoutDuplicatePracticeEvents()throws Exception{
        var f=fixture();var input=createInput(f);var pool=Executors.newFixedThreadPool(2);try{
            var a=pool.submit(()->actions.create(f.owner(),input));var b=pool.submit(()->actions.create(f.owner(),input));long id=a.get(20,TimeUnit.SECONDS).detail().action().id();assertThat(b.get(20,TimeUnit.SECONDS).detail().action().id()).isEqualTo(id);assertThat(count("action_items",f.owner())).isOne();
            Callable<String> work=()->{try{actions.complete(f.owner(),id,complete(1,true,"并发练习结果"));return "OK";}catch(ApiException conflict){return conflict.code();}};var x=pool.submit(work);var y=pool.submit(work);assertThat(List.of(x.get(20,TimeUnit.SECONDS),y.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder("OK","ACTION_CHANGED");assertThat(count("learning_events",f.owner())).isOne();
        }finally{pool.shutdownNow();}
    }
    @Test void failedEventInsertRollsBackTaskStateAndReceiptInsteadOfLeavingAnUncountedCompletion(){
        var f=fixture();var a=create(f);jdbc.execute("CREATE TRIGGER fixture_fail_learning BEFORE INSERT ON learning_events FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture failure'");try{assertThatThrownBy(()->actions.complete(f.owner(),a.action().id(),complete(1,true,"已完成"))).isInstanceOf(RuntimeException.class);}finally{jdbc.execute("DROP TRIGGER fixture_fail_learning");}
        assertThat(actions.get(f.owner(),a.action().id()).action().status()).isEqualTo("OPEN");assertThat(actions.get(f.owner(),a.action().id()).action().revision()).isOne();assertThat(count("action_event_receipts",f.owner())).isZero();assertThat(count("learning_events",f.owner())).isZero();
    }
    @Test void malformedParamsAndDatesDoNotWriteAndEventsPaginationRemainsStrict(){
        var f=fixture();var input=createInput(f);code(()->actions.create(f.owner(),new ActionCommands.Create(input.requestKey(),input.segmentId(),input.sourceFingerprint(),"x".repeat(201),"",null,true)),HttpStatus.BAD_REQUEST,"INVALID_ACTION");code(()->actions.create(f.owner(),new ActionCommands.Create(input.requestKey(),input.segmentId(),input.sourceFingerprint(),"任务","",LocalDate.MAX,true)),HttpStatus.BAD_REQUEST,"INVALID_ACTION");code(()->actions.page(f.owner(),"MASTERED",null,null,null,null,null,20),HttpStatus.BAD_REQUEST,"INVALID_ACTION");code(()->actions.events(f.owner(),LocalDate.of(2027,1,2),LocalDate.of(2027,1,1),null,20),HttpStatus.BAD_REQUEST,"INVALID_ACTION");assertThat(count("action_items",f.owner())).isZero();
        var a=create(f);actions.complete(f.owner(),a.action().id(),complete(1,true,"完成"));actions.complete(f.owner(),a.action().id(),complete(2,false,"重开"));var p=actions.events(f.owner(),null,null,null,1);assertThat(p.nextBefore()).isEqualTo(p.items().getFirst().id());assertThat(actions.events(f.owner(),null,null,p.nextBefore(),20).items()).hasSize(1);
    }
    record Login(long id,String token){}
    Login login(){var body=Map.of("username","action_"+UUID.randomUUID().toString().substring(0,8),"password","Integration-password-123");var response=http.postForEntity("/api/v1/auth/register",body,JsonNode.class);long id=response.getBody().path("id").asLong();owners.add(id);return new Login(id,http.postForEntity("/api/v1/auth/login",body,JsonNode.class).getBody().path("accessToken").asText());}
    ResponseEntity<JsonNode> call(Login owner,HttpMethod method,String path,Object body){var headers=new HttpHeaders();headers.setBearerAuth(owner.token());headers.setContentType(MediaType.APPLICATION_JSON);return http.exchange("/api/v1/actions"+path,method,new HttpEntity<>(body,headers),JsonNode.class);}
    @Test void authenticatedHttpPreviewCreateCompleteAndDeleteUseCurrentIdentityAndNoStore()throws Exception{
        var owner=login();var f=fixture(owner.id(),"操作原文：创建哈希表");var preview=call(owner,HttpMethod.POST,"/preview",new ActionCommands.Preview(f.segment()));assertThat(preview.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(preview.getHeaders().getCacheControl()).isEqualTo("no-store");var input=createInput(f);var create=call(owner,HttpMethod.POST,"",input);assertThat(create.getStatusCode()).isEqualTo(HttpStatus.OK);long id=create.getBody().path("detail").path("action").path("id").asLong();var done=call(owner,HttpMethod.PUT,"/"+id+"/completion",complete(1,true,"实际练习结果"));assertThat(done.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(done.getBody().path("detail").path("action").path("status").asText()).isEqualTo("COMPLETED");assertThat(call(owner,HttpMethod.GET,"/events?fromDate=2020-01-01&toDate=2030-01-01",null).getBody().path("items")).hasSize(1);assertThat(call(owner,HttpMethod.GET,"/progress",null).getBody().path("completedActions").asLong()).isOne();assertThat(call(owner,HttpMethod.DELETE,"/"+id+"?expectedRevision=2",null).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);assertThat(http.getForEntity("/api/v1/actions",JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
    @Test void httpStrictTypesAndInjectedOwnerOrTimeFieldsCannotProduceFalseEvents(){
        var owner=login();var foreign=fixture();var request=new HashMap<String,Object>();request.put("segmentId",foreign.segment());request.put("userId",foreign.owner());assertThat(call(owner,HttpMethod.POST,"/preview",request).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);request.put("segmentId",1.5);assertThat(call(owner,HttpMethod.POST,"/preview",request).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        var f=fixture(owner.id(),"依据原文");var input=createInput(f);var j=json.valueToTree(input);((com.fasterxml.jackson.databind.node.ObjectNode)j).put("confirmed","true");assertThat(call(owner,HttpMethod.POST,"",j).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);assertThat(count("action_items",owner.id())).isZero();
        var a=create(f);var body=json.valueToTree(complete(1,true,"用户实践结果"));((com.fasterxml.jackson.databind.node.ObjectNode)body).put("userId",foreign.owner()).put("occurredAt","2000-01-01T00:00:00Z").put("businessDate","2000-01-01");assertThat(call(owner,HttpMethod.PUT,"/"+a.action().id()+"/completion",body).getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(actions.events(owner.id(),null,null,null,20).items()).singleElement().satisfies(e->assertThat(e.businessDate()).isEqualTo(LocalDate.now(ActionRules.ZONE)));assertThat(count("learning_events",foreign.owner())).isZero();
    }
}

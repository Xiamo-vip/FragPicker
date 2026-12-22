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
class ReviewTypedCardIntegrationTest {
    private static final String SCHEMA="fragpicker_review_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="根据回忆表现安排复习。int x = 1;";
    @Autowired ReviewCardService cards;
    @Autowired ReviewDraftApprovalService approvals;
    @Autowired ReviewGenerationQueue queue;
    @Autowired ReviewDraftPreviewService previews;
    @Autowired ReviewGenerationMapper jobs;
    @Autowired ReviewScheduleService schedule;
    @Autowired com.fasterxml.jackson.databind.ObjectMapper json;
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

    void frame(long owner,long video,long at){
        jdbc.update("INSERT INTO visual_jobs(fragment_id,user_id,source_sha256,status,due_at,created_at,updated_at) VALUES(?,?,REPEAT('a',64),'PARTIAL',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",video,owner);
        jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(?,?,?,REPEAT('0',64),'fixture','frame.jpg',REPEAT('b',64),100,'OK',?,JSON_ARRAY())",video,owner,at,TEXT);
    }
    JsonNode item(String kind,int source)throws Exception{
        var n=json.createObjectNode().put("kind",kind).put("question","怎样安排复习？").put("answer","根据回忆表现安排。").put("sourceIndex",source).put("quote",TEXT);
        n.putArray("options");n.putNull("correctIndex");n.putNull("code");
        if(kind.equals("MULTIPLE_CHOICE")){n.putArray("options").add("回忆表现").add("播放次数");n.put("correctIndex",0).put("answer","回忆表现");}
        if(kind.equals("TRUE_FALSE"))n.put("answer","TRUE");
        if(kind.equals("CLOZE"))n.put("question","根据{{blank}}安排复习").put("answer","回忆表现");
        if(kind.equals("CODE_UNDERSTANDING"))n.put("code","int x = 1;");
        return n;
    }
    ReviewGenerationMapper.Row job(long owner,long segment,JsonNode item)throws Exception{
        var preview=previews.preview(owner,segment);var task=queue.enqueue(owner,UUID.randomUUID().toString(),new ReviewGenerationQueue.Confirmation(segment,preview.inputFingerprint(),preview.budget().currentQuote().fingerprint(),true));
        var root=json.createObjectNode();root.putArray("items").add(item);
        // Persisted successful protocol fixture, not a model-quality/provider test.
        jdbc.update("UPDATE review_generation_jobs SET state='SUCCEEDED',call_state='RESPONSE_SAVED',response_text=?,revision=revision+1 WHERE id=?",json.writeValueAsString(root),task.id());return jobs.get(owner,task.id());
    }
    ReviewDraftApprovalService.Approval approval(ReviewGenerationMapper.Row job){return new ReviewDraftApprovalService.Approval(UUID.randomUUID().toString(),job.revision(),0L,true,null);}
    @Test void allSixTypesRoundTripWithOwnedEvidenceAndUseSameFsrsScheduler()throws Exception{
        long owner=owner();var segment=source(owner,TEXT);frame(owner,segment.fragmentId(),2000);
        for(var kind:ReviewDrafts.Kind.values()){
            var task=job(owner,segment.id(),item(kind.name(),kind==ReviewDrafts.Kind.IMAGE_QUESTION?1:0));var created=approvals.approve(owner,task.id(),approval(task));var card=created.detail().card();
            assertThat(card.kind()).isEqualTo(kind.name());assertThat(card.origin()).isEqualTo("AI_REVIEWED");assertThat(card.content().generationJobId()).isEqualTo(task.id());assertThat(created.detail().evidenceStatus()).isEqualTo("CURRENT");assertThat(created.detail().semanticSupport()).isEqualTo("NOT_ASSESSED");
            if(kind==ReviewDrafts.Kind.MULTIPLE_CHOICE){assertThat(card.content().options()).containsExactly("回忆表现","播放次数");assertThat(card.content().correctIndex()).isZero();}
            if(kind==ReviewDrafts.Kind.IMAGE_QUESTION){assertThat(card.content().source().sourceKind()).isEqualTo("OCR");assertThat(card.content().source().sourceOrdinal()).isEqualTo(2000);}
            if(kind==ReviewDrafts.Kind.CODE_UNDERSTANDING)assertThat(card.content().code()).isEqualTo("int x = 1;");
            var result=schedule.submit(owner,card.id(),new ReviewScheduleService.Submit(UUID.randomUUID().toString(),card.revision(),"GOOD",null));assertThat(result.current().reviewCount()).isOne();assertThat(cards.get(owner,card.id()).card()).isEqualTo(card);
        }
        assertThat(cards.page(owner,null,null,20).items()).hasSize(6);assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_card_content WHERE user_id=?",Integer.class,owner)).isEqualTo(6);assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE user_id=?",Integer.class,owner)).isZero();
    }
    @Test void editedDraftIsReviewedBeforeSaveAndOldRetrySurvivesLaterEditsAndSourceChanges()throws Exception{
        long owner=owner();var segment=source(owner,TEXT);var task=job(owner,segment.id(),item("QUESTION_ANSWER",0));var edit=item("QUESTION_ANSWER",0).deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)edit).put("question","审核后的问题");var request=new ReviewDraftApprovalService.Approval(UUID.randomUUID().toString(),task.revision(),0L,true,edit);
        var card=approvals.approve(owner,task.id(),request).detail().card();assertThat(card.question()).isEqualTo("审核后的问题");schedule.submit(owner,card.id(),new ReviewScheduleService.Submit(UUID.randomUUID().toString(),card.revision(),"GOOD",null));
        var updated=cards.edit(owner,card.id(),new ReviewCardService.Edit(card.revision(),"用户再编辑","根据回忆表现安排。")).card();assertThat(schedule.get(owner,card.id()).reviewCount()).isZero();assertThat(schedule.history(owner,card.id(),null,20).items()).hasSize(1);
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",segment.fragmentId());var replay=approvals.approve(owner,task.id(),request);assertThat(replay.reused()).isTrue();assertThat(replay.detail().card()).isEqualTo(updated);assertThat(replay.detail().evidenceStatus()).isEqualTo("STALE");
        code(()->approvals.approve(owner,task.id(),new ReviewDraftApprovalService.Approval(request.requestId(),task.revision(),0L,true,null)),HttpStatus.CONFLICT,"REVIEW_CARD_CHANGED");
        cards.remove(owner,card.id(),updated.revision());code(()->approvals.approve(owner,task.id(),request),HttpStatus.CONFLICT,"REVIEW_CARD_DELETED");assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_card_content WHERE card_id=?",Integer.class,card.id())).isZero();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_events WHERE card_id=?",Integer.class,card.id())).isZero();
    }
    @Test void sourceChangedUnconfirmedForeignRevisionAndInvalidDraftNeverCreateCards()throws Exception{
        long owner=owner(),other=owner();var segment=source(owner,TEXT);var task=job(owner,segment.id(),item("QUESTION_ANSWER",0));
        code(()->approvals.approve(other,task.id(),approval(task)),HttpStatus.NOT_FOUND,"REVIEW_JOB_UNAVAILABLE");code(()->approvals.approve(owner,task.id(),new ReviewDraftApprovalService.Approval(UUID.randomUUID().toString(),task.revision(),0L,false,null)),HttpStatus.BAD_REQUEST,"INVALID_REVIEW_APPROVAL");
        code(()->approvals.approve(owner,task.id(),new ReviewDraftApprovalService.Approval(UUID.randomUUID().toString(),1L,0L,true,null)),HttpStatus.CONFLICT,"REVIEW_JOB_CHANGED");
        var bad=item("QUESTION_ANSWER",0);((com.fasterxml.jackson.databind.node.ObjectNode)bad).put("quote","来源不存在");code(()->approvals.approve(owner,task.id(),new ReviewDraftApprovalService.Approval(UUID.randomUUID().toString(),task.revision(),0L,true,bad)),HttpStatus.BAD_REQUEST,"INVALID_REVIEW_DRAFT");
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",segment.fragmentId());code(()->approvals.approve(owner,task.id(),approval(task)),HttpStatus.CONFLICT,"REVIEW_PREVIEW_CHANGED");assertThat(cards.page(owner,null,null,20).items()).isEmpty();
    }
    @Test void concurrentApprovalIsOneCardAndQuestionEditPreservesChoiceInvariants()throws Exception{
        long owner=owner();var task=job(owner,source(owner,TEXT).id(),item("MULTIPLE_CHOICE",0));var request=approval(task);var gate=new CountDownLatch(1);
        ReviewCardService.Card card;
        try(var pool=Executors.newFixedThreadPool(2)){var a=pool.submit(()->{gate.await();return approvals.approve(owner,task.id(),request);});var b=pool.submit(()->{gate.await();return approvals.approve(owner,task.id(),request);});gate.countDown();var first=a.get(10,TimeUnit.SECONDS);var second=b.get(10,TimeUnit.SECONDS);assertThat(first.detail().card().id()).isEqualTo(second.detail().card().id());assertThat(first.reused()).isNotEqualTo(second.reused());card=first.detail().card();}
        code(()->cards.edit(owner,card.id(),new ReviewCardService.Edit(card.revision(),"问题","不属于选项的答案")),HttpStatus.BAD_REQUEST,"INVALID_REVIEW_CARD");
        var updated=cards.edit(owner,card.id(),new ReviewCardService.Edit(card.revision(),"修改问题","播放次数")).card();assertThat(updated.content().correctIndex()).isOne();assertThat(updated.content().options()).containsExactly("回忆表现","播放次数");
    }
    @Test void longOcrSourceSurvivesAndForeignSourceSelectionIsRejected()throws Exception{
        long owner=owner();var initial=source(owner,TEXT);long at=3_000_000_000L;jdbc.update("UPDATE fragment_knowledge SET duration_ms=? WHERE fragment_id=?",at+1000,initial.fragmentId());frame(owner,initial.fragmentId(),at);var segment=segments.save(owner,new SegmentService.Draft(initial.fragmentId(),at,at+1,"图像"));var task=job(owner,segment.id(),item("IMAGE_QUESTION",0));var card=approvals.approve(owner,task.id(),approval(task)).detail().card();assertThat(card.content().source().sourceOrdinal()).isEqualTo(at);assertThat(card.startMs()).isEqualTo(at);
        var other=source(owner,TEXT);frame(owner,other.fragmentId(),2000);var second=job(owner,other.id(),item("QUESTION_ANSWER",0));var changed=item("IMAGE_QUESTION",1);code(()->approvals.approve(owner,second.id(),new ReviewDraftApprovalService.Approval(UUID.randomUUID().toString(),second.revision(),0L,true,changed)),HttpStatus.BAD_REQUEST,"REVIEW_DRAFT_SOURCE_CHANGED");
    }
    @Test void approvalHttpBindsOwnerAndRejectsFractionalIndexWithoutCallingModel()throws Exception{
        var credentials=Map.of("username","rt_"+UUID.randomUUID().toString().substring(0,8),"password","Integration-password-123");long owner=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class).getBody().path("id").asLong();owners.add(owner);var task=job(owner,source(owner,TEXT).id(),item("TRUE_FALSE",0));var h=new HttpHeaders();h.setBearerAuth(http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText());h.setContentType(MediaType.APPLICATION_JSON);
        String path="/api/v1/reviews/drafts/jobs/"+task.id()+"/cards";var body=new HashMap<String,Object>(Map.of("requestId",UUID.randomUUID().toString(),"jobRevision",task.revision(),"draftIndex",0,"confirmed",true,"userId",owner()));
        var result=http.postForEntity(path,new HttpEntity<>(body,h),JsonNode.class);assertThat(result.getStatusCode()).isEqualTo(HttpStatus.CREATED);assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");assertThat(result.getBody().path("detail").path("card").path("kind").asText()).isEqualTo("TRUE_FALSE");assertThat(http.postForEntity(path,new HttpEntity<>(body,h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        body.put("draftIndex",0.5);assertThat(http.postForEntity(path,new HttpEntity<>(body,h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);assertThat(http.postForEntity(path,body,JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
    @Test void sidecarWriteFailureRollsBackCardAndRequestCanBeRetried()throws Exception{
        long owner=owner(),other=owner();var task=job(owner,source(owner,TEXT).id(),item("CODE_UNDERSTANDING",0));var request=approval(task);
        jdbc.execute("CREATE TRIGGER reject_typed_content BEFORE INSERT ON review_card_content FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'");
        try{assertThatThrownBy(()->approvals.approve(owner,task.id(),request)).isInstanceOf(RuntimeException.class);}finally{jdbc.execute("DROP TRIGGER reject_typed_content");}
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_cards WHERE user_id=?",Integer.class,owner)).isZero();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_card_evidence WHERE user_id=?",Integer.class,owner)).isZero();
        var card=approvals.approve(owner,task.id(),request).detail().card();assertThat(card.kind()).isEqualTo("CODE_UNDERSTANDING");
        assertThatThrownBy(()->jdbc.update("UPDATE review_card_content SET user_id=? WHERE card_id=?",other,card.id())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        segments.remove(owner,card.segmentId());assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_card_content WHERE card_id=?",Integer.class,card.id())).isZero();
    }
    @Test void v42UpgradePreservesAnExistingManualCardAndCreationPayload()throws Exception{
        String original=System.getenv("DB_TEST_URL"),username=System.getenv("DB_TEST_USERNAME"),password=System.getenv("DB_TEST_PASSWORD");String schema="typed_upgrade_"+UUID.randomUUID().toString().replace("-","");int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);String url=address.substring(0,address.lastIndexOf('/')+1)+schema+(q<0?"":original.substring(q));
        try(var admin=java.sql.DriverManager.getConnection(original,username,password);var ddl=admin.createStatement()){
            ddl.execute("CREATE DATABASE "+schema+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
            try{
                org.flywaydb.core.Flyway.configure().dataSource(url,username,password).target("41").load().migrate();
                String before;
                try(var c=java.sql.DriverManager.getConnection(url,username,password);var st=c.createStatement()){
                    st.execute("INSERT INTO users(id,username,username_normalized,password_hash) VALUES(1,'upgrade','upgrade','fixture')");
                    st.execute("INSERT INTO fragments(id,user_id,source_url,source_hash,source_host,business_date,business_zone,status,created_at) VALUES(1,1,'https://b23.tv/fixture',REPEAT('a',64),'b23.tv','2026-12-22','Asia/Shanghai','READY',UTC_TIMESTAMP(3))");
                    st.execute("INSERT INTO knowledge_segments(id,user_id,fragment_id,start_ms,end_ms,note,created_at,updated_at) VALUES(1,1,1,0,1000,'旧笔记',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    st.execute("INSERT INTO review_cards(id,user_id,fragment_id,segment_id,request_id,creation_payload,question,answer,revision,created_at,updated_at) VALUES(1,1,1,1,'00000000-0000-0000-0000-000000000001',JSON_OBJECT('segmentId',1,'question','旧问题','answer','旧答案'),'旧问题','旧答案',3,UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))");
                    try(var row=st.executeQuery("SELECT CAST(creation_payload AS CHAR) FROM review_cards WHERE id=1")){assertThat(row.next()).isTrue();before=row.getString(1);}
                }
                var flyway=org.flywaydb.core.Flyway.configure().dataSource(url,username,password).target("42").load();assertThat(flyway.migrate().migrationsExecuted).isOne();assertThat(flyway.migrate().migrationsExecuted).isZero();
                try(var c=java.sql.DriverManager.getConnection(url,username,password);var st=c.createStatement();var row=st.executeQuery("SELECT c.question,c.answer,c.revision,CAST(c.creation_payload AS CHAR),t.card_id FROM review_cards c LEFT JOIN review_card_content t ON t.card_id=c.id WHERE c.id=1")){
                    assertThat(row.next()).isTrue();assertThat(row.getString(1)).isEqualTo("旧问题");assertThat(row.getString(2)).isEqualTo("旧答案");assertThat(row.getLong(3)).isEqualTo(3);assertThat(row.getString(4)).isEqualTo(before);assertThat(row.getObject(5)).isNull();
                }
            }finally{ddl.execute("DROP DATABASE "+schema);}
        }
    }

}

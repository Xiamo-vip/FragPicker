package com.fragpicker.review.chat;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.chat.*;
import com.fragpicker.chat.persistence.*;
import com.fragpicker.chat.turn.ChatTurnResult;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.KnowledgeResultMapper;
import com.fragpicker.knowledge.segment.*;
import com.fragpicker.review.*;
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
class ChatReviewIntegrationTest {
    static final String SCHEMA="fragpicker_chat_review_"+UUID.randomUUID().toString().replace("-","");
    static final String TEXT="根据回忆表现安排复习。int x = 1;";
    @Autowired ReviewQuestionsReader reader;@Autowired ChatReviewService service;@Autowired ChatReviewMapper drafts;
    @Autowired ChatTurnStore turns;@Autowired ChatSessionService sessions;@Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;@Autowired SegmentService segments;@Autowired ReviewCardService cards;
    @Autowired ReviewScheduleService schedule;@Autowired JdbcTemplate jdbc;@Autowired ObjectMapper json;@Autowired TestRestTemplate http;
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
    @AfterAll static void drop()throws Exception{try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}}
    record Account(long id,String token){}
    record Generated(Account account,long session,long turn,ReviewQuestions.Context context){}
    static String key(){return UUID.randomUUID().toString();}
    Account account(){var credentials=Map.of("username","chatrev_"+key().replace("-","").substring(0,12),"password","Integration-password-123");
        var registered=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class);assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long owner=registered.getBody().path("id").asLong();owners.add(owner);var logged=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class);
        assertThat(logged.getStatusCode()).isEqualTo(HttpStatus.OK);return new Account(owner,logged.getBody().path("accessToken").asText());}
    long video(Account a,boolean visual){
        long video=submissions.submit(a.id(),key(),new SubmissionRequest("https://b23.tv/"+key(),null)).fragmentId();
        knowledge.insert(video,a.id(),5000,"测试摘要","[]");knowledge.insertSentence(video,a.id(),0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,1000,3000,TEXT));
        jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",video);
        if(visual){jdbc.update("INSERT INTO visual_jobs(fragment_id,user_id,source_sha256,status,due_at,created_at,updated_at) VALUES(?,?,REPEAT('a',64),'PARTIAL',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",video,a.id());
            jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(?,?,1000,REPEAT('0',64),'fixture','frame.jpg',REPEAT('b',64),100,'OK',?,JSON_ARRAY())",video,a.id(),TEXT);}
        return video;
    }
    JsonNode item(ReviewQuestions.Context context,String kind){
        int index=0;for(int i=0;i<context.sources().size();i++)if(context.sources().get(i).sourceKind().equals(kind.equals("IMAGE_QUESTION")?"OCR":"TRANSCRIPT")){index=i;break;}
        var n=json.createObjectNode().put("kind",kind).put("question","根据什么安排复习？").put("answer","根据回忆表现。").put("sourceIndex",index).put("quote",TEXT);
        n.putArray("options");n.putNull("correctIndex");n.putNull("code");
        if(kind.equals("MULTIPLE_CHOICE")){n.putArray("options").add("回忆表现").add("播放次数");n.put("answer","回忆表现").put("correctIndex",0);}
        if(kind.equals("TRUE_FALSE"))n.put("answer","TRUE");
        if(kind.equals("CLOZE"))n.put("question","根据{{blank}}安排复习").put("answer","回忆表现");
        if(kind.equals("CODE_UNDERSTANDING"))n.put("code","int x = 1;");return n;
    }
    Generated generate(Account a,long video,String kind,Long savedSegment)throws Exception {
        var request=savedSegment==null?new ReviewQuestions.Request(null,video,0L,5000L,1L,List.of(kind)):new ReviewQuestions.Request(savedSegment,null,null,null,1L,List.of(kind));
        var context=reader.read(a.id(),request).context();long session=sessions.create(a.id(),key(),new CreateSessionRequest("复习草稿")).sessionId();
        var ticket=turns.begin(a.id(),session,key(),"请出一道题").turn();var root=json.createObjectNode();root.putArray("items").add(item(context,kind));
        assertThat(turns.complete(ticket,new ChatTurnResult("已生成1道草稿，尚未保存。",List.of(),false,2,1,new ReviewQuestions.Payload(context,json.writeValueAsString(root))))).isTrue();
        return new Generated(a,session,ticket.id(),context);
    }
    Generated fixture()throws Exception {var a=account();return generate(a,video(a,false),"QUESTION_ANSWER",null);}
    ChatReviewService.Confirm confirm(Generated g,String request){return new ChatReviewService.Confirm(request,0L,g.context().fingerprint(),true,null);}
    String path(Generated g){return "/api/v1/chat/sessions/"+g.session()+"/messages/"+g.turn()+"/review-questions";}
    ResponseEntity<JsonNode> call(Account a,HttpMethod method,String path,Object body){var h=new HttpHeaders();h.setBearerAuth(a.token());return http.exchange(path,method,new HttpEntity<>(body,h),JsonNode.class);}
    long count(String table){return jdbc.queryForObject("SELECT COUNT(*) FROM "+table,Long.class);}
    @Test void generateReadAndReplayCreateNoCardSegmentReviewOrGenerationJob()throws Exception {
        var g=fixture();assertThat(count("review_cards")).isZero();assertThat(count("knowledge_segments")).isZero();
        assertThat(count("review_events")).isZero();assertThat(count("review_generation_jobs")).isZero();assertThat(count("model_usage")).isZero();
        var response=call(g.account(),HttpMethod.GET,path(g),null);assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().path("status").asText()).isEqualTo("CURRENT");assertThat(response.getBody().path("items")).hasSize(1);
        assertThat(response.getBody().toString()).doesNotContain("\"owner\"","contextJson","responseJson");
        assertThat(turns.get(g.account().id(),g.session(),g.turn()).reviewQuestionsAvailable()).isTrue();
        assertThat(call(g.account(),HttpMethod.GET,path(g),null).getBody()).isEqualTo(response.getBody());assertThat(count("review_cards")).isZero();
    }
    @Test void confirmationIsMandatoryThenExactlyOnceCardAndRangeSave()throws Exception {
        var g=fixture();var body=confirm(g,key());
        var unconfirmed=new ChatReviewService.Confirm(body.requestId(),0L,body.inputFingerprint(),false,null);
        assertThat(call(g.account(),HttpMethod.POST,path(g)+"/approvals",unconfirmed).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(count("review_cards")).isZero();assertThat(count("knowledge_segments")).isZero();
        var first=call(g.account(),HttpMethod.POST,path(g)+"/approvals",body);assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long card=first.getBody().path("detail").path("card").path("id").asLong();assertThat(card).isPositive();
        var replay=call(g.account(),HttpMethod.POST,path(g)+"/approvals",body);assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(replay.getBody().path("reused").asBoolean()).isTrue();
        assertThat(count("review_cards")).isOne();assertThat(count("knowledge_segments")).isOne();assertThat(count("review_states")).isZero();assertThat(count("review_events")).isZero();
        assertThat(schedule.get(g.account().id(),card).state()).isEqualTo("NEW");
        assertThat(call(g.account(),HttpMethod.POST,path(g)+"/approvals",confirm(g,key())).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }
    @Test void allSixKindsKeepEvidenceAndChatProvenanceWithoutFakeGenerationJob()throws Exception {
        var a=account();long video=video(a,true);
        for(var kind:ReviewDrafts.Kind.values()) {
            var g=generate(a,video,kind.name(),null);var saved=service.approve(a.id(),g.session(),g.turn(),confirm(g,key()));var card=saved.detail().card();
            assertThat(card.kind()).isEqualTo(kind.name());assertThat(card.content().generationJobId()).isNull();assertThat(card.content().chatTurnId()).isEqualTo(g.turn());
            assertThat(saved.detail().evidenceStatus()).isEqualTo("CURRENT");assertThat(saved.detail().semanticSupport()).isEqualTo("NOT_ASSESSED");
        }
        assertThat(count("review_cards")).isEqualTo(6);assertThat(count("knowledge_segments")).isOne();
    }
    @Test void anotherAccountCannotReadApproveOrSelectOwnersRange()throws Exception {
        var g=fixture();var other=account();assertThat(call(other,HttpMethod.GET,path(g),null).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(call(other,HttpMethod.POST,path(g)+"/approvals",confirm(g,key())).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThatThrownBy(()->reader.read(other.id(),new ReviewQuestions.Request(null,g.context().fragmentId(),0L,5000L,null,null))).isInstanceOf(ApiException.class);
        assertThat(count("review_cards")).isZero();
    }
    @Test void originalSourceChangeMakesDraftStaleAndApprovalDoesNotWrite()throws Exception {
        var g=fixture();jdbc.update("UPDATE fragment_sentences SET content='原文已更正' WHERE fragment_id=?",g.context().fragmentId());
        assertThat(service.get(g.account().id(),g.session(),g.turn()).status()).isEqualTo("STALE");
        assertThat(call(g.account(),HttpMethod.POST,path(g)+"/approvals",confirm(g,key())).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(count("review_cards")).isZero();assertThat(count("knowledge_segments")).isZero();
    }
    @Test void explicitEditKeepsSourceAndIsRevalidated()throws Exception {
        var g=fixture();var edited=item(g.context(),"QUESTION_ANSWER").deepCopy();((com.fasterxml.jackson.databind.node.ObjectNode)edited).put("question","请说明如何安排复习？");
        var input=new ChatReviewService.Confirm(key(),0L,g.context().fingerprint(),true,edited);
        var card=service.approve(g.account().id(),g.session(),g.turn(),input).detail().card();assertThat(card.question()).isEqualTo("请说明如何安排复习？");
        cards.edit(g.account().id(),card.id(),new ReviewCardService.Edit(1L,"重新表达的问题","根据回忆表现。"));assertThat(cards.get(g.account().id(),card.id()).card().content().chatTurnId()).isEqualTo(g.turn());
        ((com.fasterxml.jackson.databind.node.ObjectNode)edited).put("quote","伪造引用");
        assertThatThrownBy(()->service.approve(g.account().id(),g.session(),g.turn(),new ChatReviewService.Confirm(input.requestId(),0L,g.context().fingerprint(),true,edited))).isInstanceOf(ApiException.class);
    }
    @Test void invalidEditedQuoteAndWrongFingerprintFailBeforeAnySave()throws Exception {
        var g=fixture();var edited=(com.fasterxml.jackson.databind.node.ObjectNode)item(g.context(),"QUESTION_ANSWER");edited.put("quote","不在资料中的引文");
        assertThat(call(g.account(),HttpMethod.POST,path(g)+"/approvals",new ChatReviewService.Confirm(key(),0L,g.context().fingerprint(),true,edited)).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(call(g.account(),HttpMethod.POST,path(g)+"/approvals",new ChatReviewService.Confirm(key(),0L,"b".repeat(64),true,null)).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(count("review_cards")).isZero();assertThat(count("knowledge_segments")).isZero();
    }
    @Test void concurrentSameRequestHasOneCreationAndOneReplay()throws Exception {
        var g=fixture();var input=confirm(g,key());var start=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try {
            Callable<ReviewCardService.Created> action=()->{start.await();return service.approve(g.account().id(),g.session(),g.turn(),input);};
            var a=pool.submit(action);var b=pool.submit(action);start.countDown();var x=a.get(30,TimeUnit.SECONDS);var y=b.get(30,TimeUnit.SECONDS);
            assertThat(x.detail().card().id()).isEqualTo(y.detail().card().id());assertThat(List.of(x.reused(),y.reused())).containsExactlyInAnyOrder(false,true);
            assertThat(count("review_cards")).isOne();assertThat(count("chat_review_approvals")).isOne();
        }finally{pool.shutdownNow();}
    }
    @Test void deletedCardDoesNotRecreateOnRetryAndChatDeletionDoesNotDeleteApprovedCard()throws Exception {
        var g=fixture();var input=confirm(g,key());long card=service.approve(g.account().id(),g.session(),g.turn(),input).detail().card().id();
        cards.remove(g.account().id(),card,1L);assertThat(call(g.account(),HttpMethod.POST,path(g)+"/approvals",input).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(count("review_cards")).isOne();jdbc.update("DELETE FROM chat_sessions WHERE id=?",g.session());assertThat(count("chat_review_drafts")).isZero();assertThat(count("review_cards")).isOne();
    }
    @Test void deletingSourceCleansDraftCardAndApprovalButKeepsTextHistory()throws Exception {
        var g=fixture();service.approve(g.account().id(),g.session(),g.turn(),confirm(g,key()));jdbc.update("DELETE FROM fragments WHERE id=?",g.context().fragmentId());
        assertThat(count("chat_review_drafts")).isZero();assertThat(count("chat_review_approvals")).isZero();assertThat(count("review_cards")).isZero();
        assertThat(turns.get(g.account().id(),g.session(),g.turn()).answer()).contains("草稿");assertThat(turns.get(g.account().id(),g.session(),g.turn()).reviewQuestionsAvailable()).isFalse();
    }
    @Test void changedEvidenceRollsBackChatCompletionAndStoredDraftAtomically()throws Exception {
        var a=account();long video=video(a,false);var c=reader.read(a.id(),new ReviewQuestions.Request(null,video,0L,5000L,null,null)).context();
        long session=sessions.create(a.id(),key(),new CreateSessionRequest(null)).sessionId();var ticket=turns.begin(a.id(),session,key(),"出题").turn();
        jdbc.update("UPDATE fragment_sentences SET content='改变后的资料' WHERE fragment_id=?",video);
        assertThatThrownBy(()->turns.complete(ticket,new ChatTurnResult("草稿",List.of(),false,2,1,new ReviewQuestions.Payload(c,ChatReviewFixtures.response())))).isInstanceOf(ApiException.class);
        assertThat(turns.get(a.id(),session,ticket.id()).state()).isEqualTo("RUNNING");assertThat(count("chat_review_drafts")).isZero();
    }
    @Test void deletingSavedRangePreventsOldConfirmationFromResurrectingSegmentOrCard()throws Exception {
        var g=fixture();var input=confirm(g,key());long segment=service.approve(g.account().id(),g.session(),g.turn(),input).detail().card().segmentId();
        segments.remove(g.account().id(),segment);
        // This was the failure path: an old confirmed request could otherwise silently recreate the deleted range.
        assertThat(call(g.account(),HttpMethod.POST,path(g)+"/approvals",input).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(count("chat_review_drafts")).isZero();assertThat(count("review_cards")).isZero();assertThat(count("knowledge_segments")).isZero();
        assertThat(turns.get(g.account().id(),g.session(),g.turn()).reviewQuestionsAvailable()).isFalse();
    }
    @Test void deletingAlreadySavedInputSegmentCleansUnapprovedDraftToo()throws Exception {
        var a=account();long video=video(a,false);long segment=segments.save(a.id(),new SegmentService.Draft(video,0L,5000L,null)).id();
        var g=generate(a,video,"QUESTION_ANSWER",segment);segments.remove(a.id(),segment);
        assertThat(count("chat_review_drafts")).isZero();assertThat(service.get(a.id(),g.session(),g.turn()).status()).isEqualTo("NOT_AVAILABLE");
    }
    @Test void malformedStoredDraftIsNotRenderedOrApproved()throws Exception {
        var g=fixture();jdbc.update("UPDATE chat_review_drafts SET response_json=JSON_OBJECT('items',JSON_ARRAY(JSON_OBJECT('kind','BAD'))) WHERE turn_id=?",g.turn());
        assertThat(service.get(g.account().id(),g.session(),g.turn()).status()).isEqualTo("INVALID_RESPONSE");
        assertThat(call(g.account(),HttpMethod.POST,path(g)+"/approvals",confirm(g,key())).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);assertThat(count("review_cards")).isZero();
    }
}

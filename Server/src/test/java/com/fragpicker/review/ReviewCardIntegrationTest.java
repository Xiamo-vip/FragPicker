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
class ReviewCardIntegrationTest {
    private static final String SCHEMA="fragpicker_review_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="间隔重复需要根据回忆表现安排下一次复习。";
    @Autowired ReviewCardService cards;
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

    @Test void sourceSnapshotsAreTimedOwnedAndDoNotClaimAnswerSupport(){
        long owner=owner();var s=source(owner,TEXT);var result=cards.create(owner,draft(s.id()));
        assertThat(result.reused()).isFalse();var d=result.detail();
        assertThat(d.card().fragmentId()).isEqualTo(s.fragmentId());assertThat(d.card().segmentId()).isEqualTo(s.id());
        assertThat(d.card().startMs()).isEqualTo(1000);assertThat(d.card().endMs()).isEqualTo(3000);
        assertThat(d.card().origin()).isEqualTo("USER");assertThat(d.card().kind()).isEqualTo("QUESTION_ANSWER");
        assertThat(d.evidenceStatus()).isEqualTo("CURRENT");assertThat(d.semanticSupport()).isEqualTo("NOT_ASSESSED");
        assertThat(d.evidence()).singleElement().satisfies(e->{assertThat(e.excerpt()).isEqualTo(TEXT);assertThat(e.current()).isTrue();});
    }
    @Test void requestReplayRemainsIdempotentAfterEditsAndConflictingPayloadNeverOverwrites(){
        long owner=owner();var s=source(owner,TEXT);var draft=draft(s.id());var c=cards.create(owner,draft).detail().card();
        var changed=cards.edit(owner,c.id(),new ReviewCardService.Edit(c.revision(),"我修改的问题","我修改的答案"));
        var replay=cards.create(owner,draft);assertThat(replay.reused()).isTrue();assertThat(replay.detail().card()).isEqualTo(changed.card());
        code(()->cards.create(owner,new ReviewCardService.Create(s.id(),draft.requestId(),"不同内容","不同答案")),HttpStatus.CONFLICT,"REVIEW_CARD_CHANGED");
        assertThat(cards.page(owner,null,null,20).items()).hasSize(1);
    }
    @Test void concurrentCreatesWithSameRequestProduceOneCardAndOneSnapshot()throws Exception{
        long owner=owner();var s=source(owner,TEXT);var draft=draft(s.id());var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var a=pool.submit(()->{gate.await();return cards.create(owner,draft);});var b=pool.submit(()->{gate.await();return cards.create(owner,draft);});gate.countDown();
            var first=a.get(10,TimeUnit.SECONDS);var second=b.get(10,TimeUnit.SECONDS);
            assertThat(first.detail().card().id()).isEqualTo(second.detail().card().id());assertThat(first.reused()).isNotEqualTo(second.reused());
        }
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_card_evidence WHERE user_id=?",Integer.class,owner)).isOne();
    }
    @Test void staleEditsAndDeletesConflictEvenIfSubmittedTextMatches(){
        long owner=owner();var c=create(owner,source(owner,TEXT).id());var next=cards.edit(owner,c.id(),new ReviewCardService.Edit(c.revision(),"改过的问题","新答案")).card();
        code(()->cards.edit(owner,c.id(),new ReviewCardService.Edit(c.revision(),next.question(),next.answer())),HttpStatus.CONFLICT,"REVIEW_CARD_CHANGED");
        code(()->cards.remove(owner,c.id(),c.revision()),HttpStatus.CONFLICT,"REVIEW_CARD_CHANGED");
        assertThat(cards.get(owner,c.id()).card().revision()).isEqualTo(2);
    }
    @Test void deletionScrubsPrivateContentAndDelayedCreateCannotResurrectIt(){
        long owner=owner();var s=source(owner,TEXT);var d=draft(s.id());var c=cards.create(owner,d).detail().card();
        cards.remove(owner,c.id(),c.revision());cards.remove(owner,c.id(),c.revision());
        code(()->cards.get(owner,c.id()),HttpStatus.NOT_FOUND,"REVIEW_CARD_UNAVAILABLE");
        code(()->cards.create(owner,d),HttpStatus.CONFLICT,"REVIEW_CARD_DELETED");
        var stored=jdbc.queryForMap("SELECT question,answer,creation_payload,deleted FROM review_cards WHERE id=?",c.id());
        assertThat(stored.get("question")).isEqualTo("");assertThat(stored.get("answer")).isEqualTo("");assertThat(stored.get("creation_payload")).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_card_evidence WHERE card_id=?",Integer.class,c.id())).isZero();
        assertThat(cards.page(owner,null,null,20).items()).isEmpty();
        assertThat(create(owner,s.id()).id()).isNotEqualTo(c.id());
    }
    @Test void fullSourceChangesOutsideExcerptAreStaleAndNeverSilentlyRewritten(){
        long owner=owner();var s=source(owner,TEXT+"后".repeat(1100));var c=create(owner,s.id());
        assertThat(cards.get(owner,c.id()).evidence().getFirst().truncated()).isTrue();
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'尾部变化') WHERE fragment_id=?",s.fragmentId());
        var d=cards.get(owner,c.id());assertThat(d.evidenceStatus()).isEqualTo("STALE");assertThat(d.evidence().getFirst().excerpt()).doesNotContain("尾部变化");
        cards.edit(owner,c.id(),new ReviewCardService.Edit(c.revision(),"保留个人理解","并不声称原文仍有效"));
        assertThat(cards.get(owner,c.id()).evidenceStatus()).isEqualTo("STALE");
        jdbc.update("DELETE FROM fragment_sentences WHERE fragment_id=?",s.fragmentId());assertThat(cards.get(owner,c.id()).evidenceStatus()).isEqualTo("STALE");
    }
    @Test void emptySourceAllowsExplicitManualCardWithoutFabricatingEvidence(){
        long owner=owner();var s=source(owner,null);var c=create(owner,s.id());
        assertThat(cards.get(owner,c.id()).evidenceStatus()).isEqualTo("NO_EVIDENCE");assertThat(cards.get(owner,c.id()).evidence()).isEmpty();
    }
    @Test void transcriptSnapshotIsBoundedAndPreservesZeroDurationSentencePoints(){
        long owner=owner();var s=source(owner,TEXT);
        for(int i=1;i<=40;i++)knowledge.insertSentence(s.fragmentId(),owner,i,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",i+1,1000+i,i==1?1001:1100+i,"句子"+i));
        var c=create(owner,s.id());var d=cards.get(owner,c.id());
        assertThat(d.evidence()).hasSize(32);assertThat(d.evidenceScope()).isEqualTo("SNAPSHOT_MAX_32_TRANSCRIPT_60_OCR");
        assertThat(d.evidence()).filteredOn(e->e.sourceOrdinal()==1).singleElement().satisfies(e->{assertThat(e.startMs()).isEqualTo(1001);assertThat(e.endMs()).isEqualTo(1001);assertThat(e.current()).isTrue();});
    }
    @Test void snapshotUsesCurrentOriginalNotStaleSavedSegmentExcerpt(){
        long owner=owner();var s=source(owner,TEXT);jdbc.update("UPDATE fragment_sentences SET content='当前原文' WHERE fragment_id=?",s.fragmentId());
        assertThat(segments.detail(owner,s.id()).evidence().getFirst().excerpt()).isEqualTo(TEXT);
        var c=create(owner,s.id());assertThat(cards.get(owner,c.id()).evidence().getFirst().excerpt()).isEqualTo("当前原文");
    }
    @Test void ocrUsesExactFramePointAndLongOrdinalAndDetectsChangedStatus(){
        long owner=owner();var s=source(owner,null);long at=3_000_000_000L;
        jdbc.update("UPDATE fragment_knowledge SET duration_ms=? WHERE fragment_id=?",at+5000,s.fragmentId());
        jdbc.update("INSERT INTO visual_jobs(fragment_id,user_id,source_sha256,status,due_at,created_at,updated_at) VALUES(?,?,REPEAT('a',64),'PARTIAL',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",s.fragmentId(),owner);
        jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(?,?,?,REPEAT('0',64),'fixture','frame.jpg',REPEAT('b',64),100,'OK','代码原文',JSON_ARRAY())",s.fragmentId(),owner,at);
        var segment=segments.save(owner,new SegmentService.Draft(s.fragmentId(),at,at+1,"画面知识"));var c=create(owner,segment.id());
        var e=cards.get(owner,c.id()).evidence().getFirst();assertThat(e.sourceOrdinal()).isEqualTo(at);assertThat(e.startMs()).isEqualTo(at);assertThat(e.endMs()).isEqualTo(at);
        assertThat(e.sourceKind()).isEqualTo("OCR");assertThat(e.current()).isTrue();
        jdbc.update("UPDATE fragment_visual_frames SET ocr_status='FAILED',ocr_text=NULL,ocr_evidence=NULL WHERE fragment_id=?",s.fragmentId());assertThat(cards.get(owner,c.id()).evidenceStatus()).isEqualTo("STALE");
    }
    @Test void sourceAndOwnerDeletionCascadeBothCardsAndEvidenceIncludingTombstones(){
        long owner=owner();var s=source(owner,TEXT);var a=create(owner,s.id());var b=create(owner,s.id());cards.remove(owner,b.id(),b.revision());
        segments.remove(owner,s.id());assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_cards WHERE user_id=?",Integer.class,owner)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_card_evidence WHERE user_id=?",Integer.class,owner)).isZero();
        var next=source(owner,TEXT);create(owner,next.id());jdbc.update("DELETE FROM fragments WHERE id=?",next.fragmentId());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_cards WHERE user_id=?",Integer.class,owner)).isZero();
        create(owner,source(owner,TEXT).id());jdbc.update("DELETE FROM users WHERE id=?",owner);assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_card_evidence WHERE user_id=?",Integer.class,owner)).isZero();
    }
    @Test void databaseRejectsCrossOwnerSegmentAndEvidenceLinks(){
        long owner=owner(),foreign=owner();var a=source(owner,TEXT);var b=source(foreign,TEXT);var c=create(owner,a.id());
        assertThatThrownBy(()->jdbc.update("UPDATE review_cards SET segment_id=?,fragment_id=? WHERE id=?",b.id(),b.fragmentId(),c.id())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(()->jdbc.update("UPDATE review_card_evidence SET user_id=? WHERE card_id=?",foreign,c.id())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }
    @Test void snapshotInsertFailureRollsBackCardAndRequestReservation(){
        long owner=owner();var s=source(owner,TEXT);var d=draft(s.id());
        jdbc.execute("CREATE TRIGGER reject_review BEFORE INSERT ON review_card_evidence FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'");
        try{assertThatThrownBy(()->cards.create(owner,d)).isInstanceOf(RuntimeException.class);}finally{jdbc.execute("DROP TRIGGER reject_review");}
        assertThat(cards.page(owner,null,null,20).items()).isEmpty();assertThat(cards.create(owner,d).reused()).isFalse();
    }
    @Test void keysetPaginationAndSegmentFilterAreStableAcrossDeletionAndOwners(){
        long owner=owner(),foreign=owner();var s=source(owner,TEXT);var first=create(owner,s.id());var second=create(owner,s.id());var third=create(owner,source(owner,TEXT).id());create(foreign,source(foreign,TEXT).id());
        var page=cards.page(owner,null,null,2);assertThat(page.items()).extracting(ReviewCardService.Card::id).containsExactly(third.id(),second.id());assertThat(page.nextBefore()).isEqualTo(second.id());
        cards.remove(owner,second.id(),second.revision());assertThat(cards.page(owner,null,page.nextBefore(),2).items()).extracting(ReviewCardService.Card::id).containsExactly(first.id());
        assertThat(cards.page(owner,s.id(),null,20).items()).extracting(ReviewCardService.Card::id).containsExactly(first.id());
    }
    @Test void invalidInputsAndDisabledOwnersCannotWrite(){
        long owner=owner();var s=source(owner,TEXT);var d=draft(s.id());
        for(var bad:List.of(new ReviewCardService.Create(s.id(),"bad","q","a"),new ReviewCardService.Create(s.id(),d.requestId()," ","a"),new ReviewCardService.Create(s.id(),d.requestId(),"q","a".repeat(2001))))
            code(()->cards.create(owner,bad),HttpStatus.BAD_REQUEST,"INVALID_REVIEW_CARD");
        code(()->cards.page(owner,null,null,51),HttpStatus.BAD_REQUEST,"INVALID_REVIEW_CARD");
        code(()->cards.page(owner,null,0L,20),HttpStatus.BAD_REQUEST,"INVALID_REVIEW_CARD");
        jdbc.update("UPDATE users SET enabled=FALSE WHERE id=?",owner);code(()->cards.create(owner,d),HttpStatus.UNAUTHORIZED,"SESSION_INVALID");
    }
    @Test void authenticatedHttpBindsCurrentOwnerAndProvidesCrudWithoutCloudCalls(){
        var credentials=Map.of("username","rev_http_"+UUID.randomUUID().toString().substring(0,8),"password","Integration-password-123");
        var registered=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class);long owner=registered.getBody().path("id").asLong();owners.add(owner);var s=source(owner,TEXT);
        long other=owner();var foreign=create(other,source(other,TEXT).id());
        String token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();var headers=new HttpHeaders();headers.setBearerAuth(token);headers.setContentType(MediaType.APPLICATION_JSON);
        var body=new HashMap<String,Object>();body.put("segmentId",s.id());body.put("requestId",UUID.randomUUID().toString());body.put("question","HTTP 问题");body.put("answer","HTTP 答案");body.put("userId",other);
        var created=http.exchange("/api/v1/reviews/cards",HttpMethod.POST,new HttpEntity<>(body,headers),JsonNode.class);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);assertThat(created.getHeaders().getCacheControl()).isEqualTo("no-store");long id=created.getBody().path("detail").path("card").path("id").asLong();
        assertThat(cards.get(owner,id).card().question()).isEqualTo("HTTP 问题");
        assertThat(http.exchange("/api/v1/reviews/cards",HttpMethod.POST,new HttpEntity<>(body,headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        for(var method:List.of(HttpMethod.GET,HttpMethod.PUT,HttpMethod.DELETE)){
            var request=method==HttpMethod.PUT?new HttpEntity<>(Map.of("revision",1,"question","q","answer","a"),headers):new HttpEntity<>(headers);
            assertThat(http.exchange("/api/v1/reviews/cards/"+foreign.id()+"?revision=1",method,request,JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        }
        body.put("segmentId",foreign.segmentId());body.put("requestId",UUID.randomUUID().toString());assertThat(http.exchange("/api/v1/reviews/cards",HttpMethod.POST,new HttpEntity<>(body,headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        body.put("segmentId",1.5);assertThat(http.exchange("/api/v1/reviews/cards",HttpMethod.POST,new HttpEntity<>(body,headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.getForEntity("/api/v1/reviews/cards",JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        var edited=http.exchange("/api/v1/reviews/cards/"+id,HttpMethod.PUT,new HttpEntity<>(Map.of("revision",1,"question","修改问题","answer","修改答案"),headers),JsonNode.class);assertThat(edited.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(edited.getBody().path("card").path("revision").asLong()).isEqualTo(2);
        assertThat(http.exchange("/api/v1/reviews/cards/"+id+"?revision=2",HttpMethod.DELETE,new HttpEntity<>(headers),Void.class).getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE user_id=?",Integer.class,owner)).isZero();
    }
}

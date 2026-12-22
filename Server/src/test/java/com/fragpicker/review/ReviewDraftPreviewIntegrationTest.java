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
class ReviewDraftPreviewIntegrationTest {
    private static final String SCHEMA="fragpicker_review_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="间隔重复需要根据回忆表现安排下一次复习。";
    @Autowired ReviewCardService cards;
    @Autowired ReviewDraftPreviewService previews;
    @Autowired SegmentService segments;
    @Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired UserAccountMapper users;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;
    @Autowired org.springframework.context.ApplicationContext context;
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

    @Test void ownedPreviewIsStableAndDoesNotGenerateCardsUsageOrReviews(){
        long owner=owner();var s=source(owner,TEXT);var a=previews.preview(owner,s.id());var b=previews.preview(owner,s.id());
        assertThat(a.inputFingerprint()).matches("[a-f0-9]{64}").isEqualTo(b.inputFingerprint());assertThat(a.sources()).hasSize(1);assertThat(a.sources().getFirst().text()).isEqualTo(TEXT);
        assertThat(a.reviewRequired()).isTrue();assertThat(a.confirmationRequired()).isTrue();assertThat(a.semanticSupport()).isEqualTo("NOT_ASSESSED");assertThat(a.notExhaustive()).isTrue();
        for(String table:List.of("review_cards","review_events","review_states","model_usage"))assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE user_id=?",Integer.class,owner)).isZero();
    }
    @Test void fullSourceHashAndSegmentRevisionInvalidateConfirmationEvenBeyondExcerpt(){
        long owner=owner();var s=source(owner,TEXT+"尾".repeat(600));var first=previews.preview(owner,s.id());assertThat(first.sources().getFirst().truncated()).isTrue();
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",s.fragmentId());var next=previews.preview(owner,s.id());
        assertThat(next.sources().getFirst().text()).isEqualTo(first.sources().getFirst().text());assertThat(next.inputFingerprint()).isNotEqualTo(first.inputFingerprint());
        segments.change(owner,s.id(),new SegmentService.Edit(s.revision(),"修改笔记"));assertThat(previews.preview(owner,s.id()).inputFingerprint()).isNotEqualTo(next.inputFingerprint());
    }
    @Test void currentRangeSelectionIsBoundedAndNoEvidenceOrForeignSegmentCannotPreview(){
        long owner=owner(),other=owner();var s=source(owner,TEXT);var foreign=source(other,TEXT);
        for(int i=1;i<=12;i++)knowledge.insertSentence(s.fragmentId(),owner,i,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",i+1,1000+i,1100+i,"片段"+i));
        assertThat(previews.preview(owner,s.id()).sources()).hasSize(6);
        code(()->previews.preview(owner,foreign.id()),HttpStatus.NOT_FOUND,"REVIEW_SEGMENT_UNAVAILABLE");
        var empty=source(owner,null);code(()->previews.preview(owner,empty.id()),HttpStatus.CONFLICT,"REVIEW_EVIDENCE_UNAVAILABLE");
        code(()->previews.preview(owner,0),HttpStatus.BAD_REQUEST,"INVALID_REVIEW_SEGMENT");
    }
    @Test void ocrUsesCurrentStatusAndPreservesLongFramePoint(){
        long owner=owner();var s=source(owner,null);long at=3_000_000_000L;
        jdbc.update("UPDATE fragment_knowledge SET duration_ms=? WHERE fragment_id=?",at+1000,s.fragmentId());
        jdbc.update("INSERT INTO visual_jobs(fragment_id,user_id,source_sha256,status,due_at,created_at,updated_at) VALUES(?,?,REPEAT('a',64),'PARTIAL',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",s.fragmentId(),owner);
        jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(?,?,?,REPEAT('0',64),'fixture','frame.jpg',REPEAT('b',64),100,'OK','界面原文',JSON_ARRAY())",s.fragmentId(),owner,at);
        var segment=segments.save(owner,new SegmentService.Draft(s.fragmentId(),at,at+1,"图文"));var p=previews.preview(owner,segment.id());assertThat(p.sources().getFirst().sourceOrdinal()).isEqualTo(at);assertThat(p.sources().getFirst().startMs()).isEqualTo(at);assertThat(p.sources().getFirst().endMs()).isEqualTo(at);
        jdbc.update("UPDATE visual_jobs SET status='FAILED' WHERE fragment_id=?",s.fragmentId());code(()->previews.preview(owner,segment.id()),HttpStatus.CONFLICT,"REVIEW_EVIDENCE_UNAVAILABLE");
    }
    @Test void realHttpBindsIdentityRejectsFractionalIdsAndReturnsNoStore(){
        var credentials=Map.of("username","rp_http_"+UUID.randomUUID().toString().substring(0,8),"password","Integration-password-123");
        long owner=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class).getBody().path("id").asLong();owners.add(owner);var s=source(owner,TEXT);long other=owner();var foreign=source(other,TEXT);
        var token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();var h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);
        var result=http.exchange("/api/v1/reviews/drafts/preview",HttpMethod.POST,new HttpEntity<>(Map.of("segmentId",s.id(),"userId",other),h),JsonNode.class);
        assertThat(result.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");assertThat(result.getBody().path("segmentId").asLong()).isEqualTo(s.id());assertThat(result.getBody().path("budget").isObject()).isTrue();assertThat(result.getBody().has("owner")).isFalse();
        assertThat(http.exchange("/api/v1/reviews/drafts/preview",HttpMethod.POST,new HttpEntity<>(Map.of("segmentId",foreign.id()),h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.exchange("/api/v1/reviews/drafts/preview",HttpMethod.POST,new HttpEntity<>(Map.of("segmentId",1.5),h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.postForEntity("/api/v1/reviews/drafts/preview",Map.of("segmentId",s.id()),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
    @Test void unusableTruncatedPrefixIsReportedAsUnavailableNotAnInternalFailure(){
        long owner=owner();var s=source(owner," ".repeat(600)+"尾部知识");
        code(()->previews.preview(owner,s.id()),HttpStatus.CONFLICT,"REVIEW_EVIDENCE_UNAVAILABLE");
    }
    @Test void generationDefaultsOffAndPublicSubmissionCannotEnableIt(){
        assertThat(context.containsBean("reviewGenerationWorker")).isFalse();
        var credentials=Map.of("username","rd_off_"+UUID.randomUUID().toString().substring(0,8),"password","Integration-password-123");
        long owner=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class).getBody().path("id").asLong();owners.add(owner);var source=source(owner,TEXT);var p=previews.preview(owner,source.id());
        var token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();var h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);h.set("Idempotency-Key",UUID.randomUUID().toString());
        var cap=http.exchange("/api/v1/reviews/drafts/capabilities",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class);assertThat(cap.getBody().path("enabled").asBoolean()).isFalse();
        var response=http.exchange("/api/v1/reviews/drafts/jobs",HttpMethod.POST,new HttpEntity<>(Map.of("segmentId",source.id(),"inputFingerprint",p.inputFingerprint(),"pricingFingerprint",p.budget().currentQuote().fingerprint(),"confirmed",true,"enabled",true),h),JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);assertThat(response.getBody().path("code").asText()).isEqualTo("REVIEW_GENERATION_DISABLED");assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM review_generation_jobs WHERE user_id=?",Integer.class,owner)).isZero();
    }

}

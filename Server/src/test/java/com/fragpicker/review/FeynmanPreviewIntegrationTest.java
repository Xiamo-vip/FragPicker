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
class FeynmanPreviewIntegrationTest {
    private static final String SCHEMA="fragpicker_review_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="间隔重复需要根据回忆表现安排下一次复习。";
    @Autowired FeynmanPreviewService feynman;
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
    void code(Runnable work,HttpStatus status,String code){assertThatThrownBy(work::run).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.status()).isEqualTo(status);assertThat(e.code()).isEqualTo(code);});}

    @Test void stableOwnedPreviewIsReadOnlyAndDoesNotPretendExecutionOrPricingIsConnected(){
        long owner=owner();var s=source(owner,TEXT);String text="我的理解：根据回忆表现安排复习。";
        var a=feynman.preview(owner,s.id(),text);var b=feynman.preview(owner,s.id(),text);
        assertThat(a.inputFingerprint()).matches("[a-f0-9]{64}").isEqualTo(b.inputFingerprint());assertThat(a.sources()).hasSize(1);assertThat(a.sources().getFirst().text()).isEqualTo(TEXT);
        assertThat(a.version()).isEqualTo(FeynmanFeedback.VERSION);assertThat(a.inputFingerprint()).isNotEqualTo(previews.preview(owner,s.id()).inputFingerprint());
        assertThat(a.notExhaustive()).isTrue();assertThat(a.confirmationRequired()).isTrue();assertThat(a.reviewRequired()).isTrue();assertThat(a.generationAvailable()).isFalse();assertThat(a.unavailableReason()).isEqualTo("FEYNMAN_GENERATION_DISABLED");assertThat(a.evidenceValidation()).isEqualTo("NOT_ASSESSED");assertThat(a.budget().coveredPurposes()).contains("FEYNMAN_FEEDBACK");
        assertThat(a.learnerCodePoints()).isEqualTo(text.codePointCount(0,text.length()));assertThat(a.toString()).doesNotContain(text,TEXT);
        assertThatThrownBy(()->a.sources().clear()).isInstanceOf(UnsupportedOperationException.class);assertReadOnly(owner);
    }
    @Test void fingerprintIncludesExactExplanationOwnerSourceAndSegmentRevision(){
        long owner=owner();var s=source(owner,TEXT+"尾".repeat(600));String explanation="我理解了复习安排。";var a=feynman.preview(owner,s.id(),explanation);
        assertThat(a.sources().getFirst().truncated()).isTrue();
        assertThat(feynman.preview(owner,s.id(),explanation+" ").inputFingerprint()).isNotEqualTo(a.inputFingerprint());
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'末尾变化') WHERE fragment_id=?",s.fragmentId());var b=feynman.preview(owner,s.id(),explanation);
        assertThat(b.sources().getFirst().text()).isEqualTo(a.sources().getFirst().text());assertThat(b.inputFingerprint()).isNotEqualTo(a.inputFingerprint());
        segments.change(owner,s.id(),new SegmentService.Edit(s.revision(),"修改个人笔记"));assertThat(feynman.preview(owner,s.id(),explanation).inputFingerprint()).isNotEqualTo(b.inputFingerprint());
        long other=owner();var foreign=source(other,TEXT);code(()->feynman.preview(owner,foreign.id(),explanation),HttpStatus.NOT_FOUND,"FEYNMAN_SEGMENT_UNAVAILABLE");assertReadOnly(owner);
    }
    @Test void invalidTextAndIdsAreExplicitAndEmptyOrCorruptEvidenceCannotPreview(){
        long owner=owner();var s=source(owner,TEXT);
        for(String text:Arrays.asList(null,"","  ","字".repeat(4001),"坏\u0000字","坏\ud800"))code(()->feynman.preview(owner,s.id(),text),HttpStatus.BAD_REQUEST,"INVALID_FEYNMAN_EXPLANATION");
        code(()->feynman.preview(owner,0,"复述"),HttpStatus.BAD_REQUEST,"INVALID_FEYNMAN_SEGMENT");var empty=source(owner,null);code(()->feynman.preview(owner,empty.id(),"复述"),HttpStatus.CONFLICT,"FEYNMAN_EVIDENCE_UNAVAILABLE");
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(CHAR(0),'坏资料') WHERE fragment_id=?",s.fragmentId());code(()->feynman.preview(owner,s.id(),"复述"),HttpStatus.CONFLICT,"FEYNMAN_EVIDENCE_UNAVAILABLE");assertReadOnly(owner);
    }
    @Test void selectionIsBoundedAndIgnoresUserNotesAsAuthoritativeVideoEvidence(){
        long owner=owner();var s=source(owner,TEXT);for(int i=1;i<=12;i++)knowledge.insertSentence(s.fragmentId(),owner,i,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",i+1,1000+i,1100+i,"片段"+i));
        var p=feynman.preview(owner,s.id(),"我自己的理解");assertThat(p.sources()).hasSize(6);assertThat(p.sources()).noneMatch(row->row.text().contains("我的知识笔记"));
        assertThat(p.evidenceScope()).isEqualTo(ReviewDraftPreviewService.SCOPE);assertReadOnly(owner);
    }
    @Test void visualEvidenceKeepsLongFrameTimeAndUnavailableVisualAnalysisIsNotClaimed(){
        long owner=owner();var s=source(owner,null);long at=3_000_000_000L;
        jdbc.update("UPDATE fragment_knowledge SET duration_ms=? WHERE fragment_id=?",at+1000,s.fragmentId());
        jdbc.update("INSERT INTO visual_jobs(fragment_id,user_id,source_sha256,status,due_at,created_at,updated_at) VALUES(?,?,REPEAT('a',64),'PARTIAL',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",s.fragmentId(),owner);
        jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(?,?,?,REPEAT('0',64),'fixture','frame.jpg',REPEAT('b',64),100,'OK','先点击A1',JSON_ARRAY())",s.fragmentId(),owner,at);
        var saved=segments.save(owner,new SegmentService.Draft(s.fragmentId(),at,at+1,"视觉片段"));var p=feynman.preview(owner,saved.id(),"我先点击A1");
        assertThat(p.sources().getFirst().sourceKind()).isEqualTo("OCR");assertThat(p.sources().getFirst().startMs()).isEqualTo(at);assertThat(p.sources().getFirst().endMs()).isEqualTo(at);
        jdbc.update("UPDATE visual_jobs SET status='FAILED' WHERE fragment_id=?",s.fragmentId());code(()->feynman.preview(owner,saved.id(),"我先点击A1"),HttpStatus.CONFLICT,"FEYNMAN_EVIDENCE_UNAVAILABLE");assertReadOnly(owner);
    }
    @Test void disabledOrDeletedAccountsAndDeletedSegmentsCannotPreview(){
        long owner=owner();var s=source(owner,TEXT);jdbc.update("UPDATE users SET enabled=FALSE WHERE id=?",owner);
        code(()->feynman.preview(owner,s.id(),"理解"),HttpStatus.UNAUTHORIZED,"SESSION_INVALID");jdbc.update("UPDATE users SET enabled=TRUE WHERE id=?",owner);
        segments.remove(owner,s.id());code(()->feynman.preview(owner,s.id(),"理解"),HttpStatus.NOT_FOUND,"FEYNMAN_SEGMENT_UNAVAILABLE");jdbc.update("DELETE FROM users WHERE id=?",owner);code(()->feynman.preview(owner,s.id(),"理解"),HttpStatus.UNAUTHORIZED,"SESSION_INVALID");
    }
    @Test void httpBindsIdentityHasNoStoreAndRejectsCoercedIdsOrNonTextExplanation(){
        var credentials=Map.of("username","fy_"+UUID.randomUUID().toString().substring(0,8),"password","Integration-password-123");
        long owner=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class).getBody().path("id").asLong();owners.add(owner);var s=source(owner,TEXT);long other=owner();var foreign=source(other,"其他人的秘密");
        var token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();var h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);
        String url="/api/v1/reviews/feynman/preview";var body=Map.of("segmentId",s.id(),"learnerText","我理解了复习安排。","userId",other,"confirmed",true,"enabled",true);
        var response=http.exchange(url,HttpMethod.POST,new HttpEntity<>(body,h),JsonNode.class);assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody().path("generationAvailable").asBoolean()).isFalse();assertThat(response.getBody().path("version").asText()).isEqualTo(FeynmanFeedback.VERSION);assertThat(response.getBody().has("owner")).isFalse();assertThat(response.getBody().has("learnerText")).isFalse();assertThat(response.getBody().toString()).doesNotContain("其他人的秘密","fixture-placeholder");
        assertThat(http.exchange(url,HttpMethod.POST,new HttpEntity<>(Map.of("segmentId",foreign.id(),"learnerText","理解"),h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        for(var invalid:List.of(Map.of("segmentId",1.5,"learnerText","理解"),Map.of("segmentId","1","learnerText","理解"),Map.of("segmentId",s.id(),"learnerText",123),Map.of("segmentId",s.id(),"learnerText",true),Map.of("segmentId",s.id()),Map.of("learnerText","理解")))
            assertThat(http.exchange(url,HttpMethod.POST,new HttpEntity<>(invalid,h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.postForEntity(url,body,JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);assertReadOnly(owner);
    }
    @Test void longExplanationIsCountedAsCodepointsAndNoLearnerTextIsPersistedOrLoggedByDto(){
        long owner=owner();var s=source(owner,TEXT);String explanation="😀".repeat(4000);var p=feynman.preview(owner,s.id(),explanation);assertThat(p.learnerCodePoints()).isEqualTo(4000);
        assertThat(new FeynmanPreviewController.Request(s.id(),explanation).toString()).doesNotContain("😀");
        assertThat(new FeynmanPreviewService.Snapshot(owner,s.id(),s.fragmentId(),s.revision(),s.startMs(),s.endMs(),FeynmanFeedback.VERSION,ReviewDraftPreviewService.SCOPE,explanation,p.sources()).toString()).doesNotContain("😀",TEXT);assertReadOnly(owner);
    }
    private void assertReadOnly(long owner){for(String table:List.of("review_cards","review_events","review_states","model_usage","review_generation_jobs","daily_digests"))assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE user_id=?",Integer.class,owner)).as(table).isZero();}
    @Test void disabledCapabilityCannotBeEnabledByHttpBodyAndDoesNotCreateJobs(){
        assertThat(context.containsBean("feynmanGenerationWorker")).isFalse();
        var credentials=Map.of("username","fyoff_"+UUID.randomUUID().toString().substring(0,8),"password","Integration-password-123");
        long owner=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class).getBody().path("id").asLong();owners.add(owner);var s=source(owner,TEXT);var p=feynman.preview(owner,s.id(),"我的复述");
        var token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();var h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);h.set("Idempotency-Key",UUID.randomUUID().toString());
        var cap=http.exchange("/api/v1/reviews/feynman/capabilities",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class);assertThat(cap.getBody().path("enabled").asBoolean()).isFalse();
        var response=http.exchange("/api/v1/reviews/feynman/jobs",HttpMethod.POST,new HttpEntity<>(Map.of("segmentId",s.id(),"learnerText","我的复述","inputFingerprint",p.inputFingerprint(),"pricingFingerprint",p.budget().currentQuote().fingerprint(),"confirmed",true,"enabled",true),h),JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);assertThat(response.getBody().path("code").asText()).isEqualTo("FEYNMAN_GENERATION_DISABLED");assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM feynman_generation_jobs WHERE user_id=?",Integer.class,owner)).isZero();assertReadOnly(owner);
    }
}

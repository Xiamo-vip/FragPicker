package com.fragpicker.knowledge.claim;

import com.fasterxml.jackson.databind.JsonNode;
import com.fragpicker.auth.*;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.*;
import com.fragpicker.knowledge.index.*;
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
class ClaimIntegrationTest {
    private static final String SCHEMA="fragpicker_claim_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="当数据量较小时，顺序扫描更合适，例如小表。";
    @Autowired ClaimService claims;
    @Autowired EnrichmentStore enrich;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired SubmissionService submissions;
    @Autowired SegmentService segments;
    @Autowired UserAccountMapper users;
    @Autowired JdbcTemplate jdbc;
    @Autowired IndexStore indexes;
    @Autowired TestRestTemplate http;
    private final List<Long> owners=new ArrayList<>();
    @DynamicPropertySource static void database(DynamicPropertyRegistry r){
        String original=System.getenv("DB_TEST_URL"),u=System.getenv("DB_TEST_USERNAME"),p=System.getenv("DB_TEST_PASSWORD");
        try(var c=java.sql.DriverManager.getConnection(original,u,p);var s=c.createStatement()){s.execute("CREATE DATABASE "+SCHEMA+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");}catch(java.sql.SQLException e){throw new IllegalStateException(e);}
        int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);
        r.add("spring.datasource.url",()->address.substring(0,address.lastIndexOf('/')+1)+SCHEMA+(q<0?"":original.substring(q)));
        r.add("spring.datasource.username",()->u);r.add("spring.datasource.password",()->p);
        r.add("fragpicker.knowledge.enrichment.enabled",()->false);r.add("fragpicker.integrations.chat.enabled",()->false);r.add("fragpicker.knowledge.index.enabled",()->false);
    }
    @AfterEach void cleanup(){for(long id:owners)jdbc.update("DELETE FROM users WHERE id=?",id);}
    @AfterAll static void drop()throws Exception{try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}}
    private long owner(){var u=new UserAccount();String n="claim_"+UUID.randomUUID().toString().replace("-","").substring(0,12);u.setUsername(n);u.setUsernameNormalized(n);u.setPasswordHash("fixture-placeholder");users.insert(u);owners.add(u.getId());return u.getId();}
    private SubmissionResponse video(long owner,String text){var item=submissions.submit(owner,UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID(),null));
        knowledge.insert(item.fragmentId(),owner,4000,"原始摘要","[]");knowledge.insertSentence(item.fragmentId(),owner,0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,1000,3000,text));
        jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",item.fragmentId());return item;}
    private ClaimContent content(){return new ClaimContent("检索策略","顺序扫描更合适",List.of("当数据量较小时"),List.of("例如小表"),"TRANSCRIPT",0,TEXT);}
    private ClaimService.View manual(long owner,long video){return claims.create(owner,new ClaimService.Create(video,content(),"个人理解，非视频原文")).claim();}
    private EnrichmentResult result(){return new EnrichmentResult("比较检索",List.of("理解条件"),List.of(EnrichmentResult.Category.TECHNOLOGY),"检索策略","理解条件",List.of(),new EnrichmentResult.ClaimExtraction(List.of(content())));}
    private EnrichmentLease lease(SubmissionResponse item){jdbc.update("UPDATE ingestion_jobs SET stage='KNOWLEDGE_PENDING',next_attempt_at='2000-01-01' WHERE id=?",item.jobId());jdbc.update("UPDATE fragments SET status='KNOWLEDGE_PENDING' WHERE id=?",item.fragmentId());return enrich.claim().orElseThrow();}
    private ClaimService.Edit edit(ClaimService.View row,String note,boolean reviewed,boolean hidden){return new ClaimService.Edit(row.revision(),row.content().topic(),row.content().conclusion(),row.content().conditions(),row.content().examples(),note,reviewed,hidden);}
    @Test void automaticExtractionCommitsGroundedClaimSharedUnitAndSampledMetadataAtomically(){
        long owner=owner();var item=video(owner,TEXT);var lease=lease(item);assertThat(enrich.complete(lease,result(),"test-model",enrich.evidence(lease))).isTrue();
        var page=claims.page(owner,item.fragmentId(),null,0,20,false);assertThat(page.items()).hasSize(1);assertThat(page.notExhaustive()).isTrue();assertThat(page.lastSampledRun().path("samplesUsed").asInt()).isOne();
        var c=page.items().getFirst();assertThat(c.origin()).isEqualTo("AI");assertThat(c.reviewedByUser()).isFalse();assertThat(c.supportStatus()).isEqualTo("NOT_ASSESSED");assertThat(c.evidence().status()).isEqualTo("CURRENT");
        assertThat(c.evidence().startMs()).isEqualTo(1000);assertThat(c.evidence().endMs()).isEqualTo(3000);assertThat(c.evidence().timeStatus()).isEqualTo("WITHIN_DURATION");
        var unit=segments.detail(owner,c.segmentId());assertThat(unit.segment().sourceOrigin()).isEqualTo("AI_CLAIM");assertThat(unit.evidence()).extracting(SegmentService.Evidence::excerpt).contains(TEXT);
        assertThat(jdbc.queryForObject("SELECT stage FROM ingestion_jobs WHERE id=?",String.class,item.jobId())).isEqualTo("INDEX_PENDING");
    }
    @Test void manualCreateIsIdempotentAndConcurrentCreatesCannotDuplicateUnitsOrClaims()throws Exception{
        long owner=owner();var video=video(owner,TEXT);var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var a=pool.submit(()->{gate.await();return manual(owner,video.fragmentId());});var b=pool.submit(()->{gate.await();return manual(owner,video.fragmentId());});gate.countDown();
            assertThat(a.get(10,TimeUnit.SECONDS).id()).isEqualTo(b.get(10,TimeUnit.SECONDS).id());
        }
        assertThat(claims.page(owner,video.fragmentId(),"检索",0,20,false).items()).hasSize(1);assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_segments WHERE user_id=?",Integer.class,owner)).isOne();
        assertThatThrownBy(()->claims.create(owner,new ClaimService.Create(video.fragmentId(),content(),"不同备注"))).isInstanceOf(com.fragpicker.common.api.ApiException.class);
    }
    @Test void userNotesAndHiddenStateSurviveRepeatedEnrichmentAndUserUnitIsNotOverwritten(){
        long owner=owner();var item=video(owner,TEXT);var saved=segments.save(owner,new SegmentService.Draft(item.fragmentId(),1000L,3000L,"用户原笔记"));
        var l=lease(item);enrich.complete(l,result(),"m",enrich.evidence(l));var c=claims.page(owner,item.fragmentId(),null,0,20,false).items().getFirst();
        c=claims.edit(owner,c.id(),edit(c,"我的修订",true,true));long revision=c.revision();var next=lease(item);enrich.complete(next,result(),"m2",enrich.evidence(next));
        var kept=claims.get(owner,c.id());assertThat(kept.revision()).isEqualTo(revision);assertThat(kept.note()).isEqualTo("我的修订");assertThat(kept.hidden()).isTrue();assertThat(claims.page(owner,item.fragmentId(),null,0,20,false).items()).isEmpty();
        assertThat(segments.detail(owner,saved.id()).segment().note()).isEqualTo("用户原笔记");assertThat(segments.detail(owner,saved.id()).segment().sourceOrigin()).isEqualTo("USER");
    }
    @Test void deletedUnitCannotBeResurrectedByLateAutomaticResponseButExplicitManualCreateCanRestore(){
        long owner=owner();var item=video(owner,TEXT);var first=lease(item);enrich.complete(first,result(),"m",enrich.evidence(first));var c=claims.page(owner,item.fragmentId(),null,0,20,false).items().getFirst();
        var pending=lease(item);var supplied=enrich.evidence(pending);segments.remove(owner,c.segmentId());
        assertThat(enrich.complete(pending,result(),"m",supplied)).isTrue();var page=claims.page(owner,item.fragmentId(),null,0,20,false);
        assertThat(page.items()).isEmpty();assertThat(page.excludedRanges()).isOne();assertThat(page.lastSampledRun().path("excludedDeletedUnits").asInt()).isOne();
        var restored=claims.create(owner,new ClaimService.Create(item.fragmentId(),content(),"主动恢复")).claim();assertThat(restored.origin()).isEqualTo("USER");assertThat(claims.page(owner,item.fragmentId(),null,0,20,false).excludedRanges()).isZero();
    }
    @Test void changedFullSourceEvenOutsideExcerptIsStaleAndRevalidationIsVersioned(){
        long owner=owner();var item=video(owner,TEXT+"后".repeat(600));var c=manual(owner,item.fragmentId());assertThat(c.evidence().truncated()).isTrue();
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'尾部变化') WHERE fragment_id=?",item.fragmentId());assertThat(claims.get(owner,c.id()).evidence().status()).isEqualTo("STALE");
        var old=c;assertThatThrownBy(()->claims.edit(owner,old.id(),edit(old,"说明",true,false))).isInstanceOf(com.fragpicker.common.api.ApiException.class);
        var revalidated=claims.revalidate(owner,c.id(),new ClaimService.Revision(c.revision()));assertThat(revalidated.evidence().status()).isEqualTo("CURRENT");assertThat(revalidated.reviewedByUser()).isFalse();
        assertThatThrownBy(()->claims.hide(owner,old.id(),new ClaimService.Revision(old.revision()))).isInstanceOf(com.fragpicker.common.api.ApiException.class);
        jdbc.update("UPDATE fragment_sentences SET content='引文已移除' WHERE fragment_id=?",item.fragmentId());assertThatThrownBy(()->claims.revalidate(owner,old.id(),new ClaimService.Revision(revalidated.revision()))).isInstanceOf(com.fragpicker.common.api.ApiException.class);
    }
    @Test void manualEvidenceBeyondFirst500UsesExactCaseSensitiveWindow(){
        long owner=owner();String tail="ExactCase 是要保留的术语。";var item=video(owner,"exactcase "+"前".repeat(650)+tail+"后".repeat(650));
        var content=new ClaimContent("术语","ExactCase",List.of(),List.of(),"TRANSCRIPT",0,tail);var c=claims.create(owner,new ClaimService.Create(item.fragmentId(),content,"")).claim();
        assertThat(c.evidence().snapshot()).contains(tail).hasSizeLessThanOrEqualTo(500);assertThat(c.evidence().status()).isEqualTo("CURRENT");
    }
    @Test void ocrKeepsFramePointAndLargeOrdinalWithoutNarrowingToInt(){
        long owner=owner();var item=video(owner,TEXT);long at=3_000_000_000L;
        jdbc.update("UPDATE fragment_knowledge SET duration_ms=? WHERE fragment_id=?",at+1000,item.fragmentId());
        jdbc.update("INSERT INTO visual_jobs(fragment_id,user_id,source_sha256,status,due_at,created_at,updated_at) VALUES(?,?,REPEAT('a',64),'READY',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",item.fragmentId(),owner);
        jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(?,?,?,REPEAT('0',64),'fixture','frame.jpg',REPEAT('b',64),100,'OK',?,JSON_ARRAY())",item.fragmentId(),owner,at,TEXT);
        var content=new ClaimContent("检索策略","顺序扫描更合适",List.of(),List.of(),"OCR",at,TEXT);var c=claims.create(owner,new ClaimService.Create(item.fragmentId(),content,"")).claim();
        assertThat(c.evidence().frameAtMs()).isEqualTo(at);assertThat(c.evidence().endMs()).isEqualTo(at);assertThat(segments.detail(owner,c.segmentId()).segment().endMs()).isEqualTo(at+1);
        assertThat(segments.detail(owner,c.segmentId()).evidence().getFirst().sourceOrdinal()).isEqualTo(at);
    }
    @Test void adoptingGeneratedUnitKeepsClaimAndDeletionOfVideoCleansAllDerivedData(){
        long owner=owner();var item=video(owner,TEXT);var l=lease(item);enrich.complete(l,result(),"m",enrich.evidence(l));var c=claims.page(owner,item.fragmentId(),null,0,20,false).items().getFirst();
        jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",item.fragmentId());var adopted=segments.save(owner,new SegmentService.Draft(item.fragmentId(),1000L,3000L,""));assertThat(adopted.sourceOrigin()).isEqualTo("USER");assertThat(claims.get(owner,c.id()).segmentId()).isEqualTo(adopted.id());
        jdbc.update("DELETE FROM fragments WHERE id=?",item.fragmentId());assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_claims WHERE user_id=?",Integer.class,owner)).isZero();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM claim_segment_exclusions WHERE user_id=?",Integer.class,owner)).isZero();
        var pending=video(owner,TEXT);var leased=lease(pending);var evidence=enrich.evidence(leased);jdbc.update("DELETE FROM users WHERE id=?",owner);
        assertThat(enrich.complete(leased,result(),"m",evidence)).isFalse();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_claims WHERE user_id=?",Integer.class,owner)).isZero();
    }
    @Test void databaseRejectsCrossOwnerAndCrossVideoUnitLinks(){
        long owner=owner(),other=owner();var a=manual(owner,video(owner,TEXT).fragmentId());var b=manual(owner,video(owner,TEXT).fragmentId());var foreign=manual(other,video(other,TEXT).fragmentId());
        for(long unit:List.of(b.segmentId(),foreign.segmentId()))assertThatThrownBy(()->jdbc.update("UPDATE knowledge_claims SET segment_id=? WHERE id=?",unit,a.id())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThat(claims.get(owner,a.id()).segmentId()).isEqualTo(a.segmentId());
    }
    @Test void claimIdsAndUserCorrectionsSurviveIndexReplacement(){
        long owner=owner();var item=video(owner,TEXT);var pending=lease(item);
        assertThat(enrich.complete(pending,result(),"fixture-model",enrich.evidence(pending))).isTrue();
        var original=claims.page(owner,item.fragmentId(),null,0,20,false).items().getFirst();
        var c=claims.edit(owner,original.id(),edit(original,"重建后仍保留的人工修订",true,false));
        float[] unit=new float[512];unit[0]=1;
        for(int generation=0;generation<2;generation++){
            jdbc.update("UPDATE ingestion_jobs SET stage='INDEX_PENDING',next_attempt_at='2000-01-01' WHERE id=?",item.jobId());var lease=indexes.claim().orElseThrow();
            var chunks=indexes.chunks(lease).stream().map(t->new IndexedChunk(t,VectorCodec.encode(unit))).toList();assertThat(indexes.complete(lease,chunks)).isTrue();
            var kept=claims.get(owner,c.id());assertThat(kept.note()).isEqualTo(c.note());assertThat(kept.revision()).isEqualTo(c.revision());
            assertThat(kept.segmentId()).isEqualTo(c.segmentId());assertThat(kept.reviewedByUser()).isTrue();assertThat(kept.userModified()).isTrue();
            assertThat(kept.evidence().status()).isEqualTo("CURRENT");
        }
    }
    @Test void failedProjectionRollsBackKnowledgeUnitsAndClaimsAndSourceChangeCannotCommit(){
        long owner=owner();var item=video(owner,TEXT);var lease=lease(item);var evidence=enrich.evidence(lease);
        jdbc.execute("CREATE TRIGGER reject_claim_insert BEFORE INSERT ON knowledge_claims FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'");
        try{assertThatThrownBy(()->enrich.complete(lease,result(),"m",evidence)).isInstanceOf(RuntimeException.class);}finally{jdbc.execute("DROP TRIGGER reject_claim_insert");}
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_segments WHERE user_id=?",Integer.class,owner)).isZero();assertThat(jdbc.queryForObject("SELECT enriched_summary FROM fragment_knowledge WHERE fragment_id=?",String.class,item.fragmentId())).isNull();
        jdbc.update("UPDATE fragment_sentences SET content='来源已变化' WHERE fragment_id=?",item.fragmentId());assertThatThrownBy(()->enrich.complete(lease,result(),"m",evidence)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void paginationScopeAndUnknownDurationsAreExplicit(){
        long owner=owner(),foreign=owner();var a=video(owner,TEXT);var b=video(owner,TEXT);var first=manual(owner,a.fragmentId());var second=manual(owner,b.fragmentId());manual(foreign,video(foreign,TEXT).fragmentId());
        var page=claims.page(owner,null,"检索",0,1,false);assertThat(page.items()).extracting(ClaimService.View::id).containsExactly(first.id());assertThat(page.nextAfter()).isEqualTo(first.id());
        assertThat(claims.page(owner,null,null,page.nextAfter(),1,false).items()).extracting(ClaimService.View::id).containsExactly(second.id());
        jdbc.update("UPDATE fragment_knowledge SET duration_ms=0 WHERE fragment_id=?",a.fragmentId());assertThat(claims.get(owner,first.id()).evidence().timeStatus()).isEqualTo("DURATION_UNKNOWN");
        jdbc.update("UPDATE fragment_knowledge SET duration_ms=500 WHERE fragment_id=?",a.fragmentId());assertThat(claims.get(owner,first.id()).evidence().timeStatus()).isEqualTo("OUT_OF_RANGE");
    }
    @Test void actualAuthenticatedHttpNeverAcceptsModelSuppliedOwnerOrForeignSource(){
        var credentials=Map.of("username","claim_http_"+UUID.randomUUID().toString().substring(0,8),"password","Integration-password-123");
        var registration=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class);long owner=registration.getBody().path("id").asLong();owners.add(owner);var source=video(owner,TEXT);long foreign=owner();var hidden=manual(foreign,video(foreign,TEXT).fragmentId());
        String token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();var headers=new HttpHeaders();headers.setBearerAuth(token);headers.setContentType(MediaType.APPLICATION_JSON);
        var body=new HashMap<String,Object>();body.put("fragmentId",source.fragmentId());body.put("content",content());body.put("note","本人笔记");body.put("userId",foreign);
        var created=http.exchange("/api/v1/claims",HttpMethod.POST,new HttpEntity<>(body,headers),JsonNode.class);assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);assertThat(created.getHeaders().getCacheControl()).isEqualTo("no-store");long id=created.getBody().path("claim").path("id").asLong();
        assertThat(claims.get(owner,id).note()).isEqualTo("本人笔记");assertThat(http.exchange("/api/v1/claims/"+hidden.id(),HttpMethod.GET,new HttpEntity<>(headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        body.put("fragmentId",hidden.fragmentId());assertThat(http.exchange("/api/v1/claims",HttpMethod.POST,new HttpEntity<>(body,headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.getForEntity("/api/v1/claims",JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(http.exchange("/api/v1/claims?limit=51",HttpMethod.GET,new HttpEntity<>(headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}

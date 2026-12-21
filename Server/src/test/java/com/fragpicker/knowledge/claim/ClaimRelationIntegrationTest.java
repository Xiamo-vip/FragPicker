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
class ClaimRelationIntegrationTest {
    private static final String SCHEMA="fragpicker_relation_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="当数据量较小时，顺序扫描更合适，例如小表。";
    @Autowired ClaimService claims;
    @Autowired ClaimRelationService comparisons;
    @Autowired ClaimRelationStore relationStore;
    @Autowired ClaimRelationMapper relationData;
    @org.springframework.test.context.bean.override.mockito.MockitoBean com.fragpicker.knowledge.search.SearchService search;
    @BeforeEach void searchFixture(){org.mockito.Mockito.when(search.hybridSegments(org.mockito.ArgumentMatchers.anyLong(),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.anyInt())).thenReturn(new com.fragpicker.knowledge.search.SearchResponse(List.of(),0));}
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
    private ClaimComparison.Context prior(long owner,long video){return relationStore.context(owner,video,new KnowledgeSource("检索策略",null,null,"顺序扫描", "[]"));}
    private EnrichmentResult compared(ClaimComparison.Context prior,ClaimComparison.Kind kind){
        var old=prior.items().getFirst();return new EnrichmentResult("比较观点",List.of("核对条件"),List.of(EnrichmentResult.Category.TECHNOLOGY),"比较观点","核对条件",List.of(),
            new EnrichmentResult.ClaimExtraction(List.of(content()),List.of(new ClaimComparison.Candidate(0,old.id(),kind,"两侧条件及结论的模型候选分析，不判定作者错误。",TEXT,old.content().quote()))));
    }
    private ClaimRelationService.View make(long owner,SubmissionResponse current,ClaimComparison.Context prior,ClaimComparison.Kind kind){var l=lease(current);assertThat(enrich.complete(l,compared(prior,kind),"fixture-model",enrich.evidence(l),prior)).isTrue();return comparisons.page(owner,current.fragmentId(),null,null,0,20,false).items().getFirst();}
    @Test void projectsAllFiveKindsToDifferentOwnedVideoPairsWithBothOriginalBases(){
        long owner=owner();var historical=manual(owner,video(owner,TEXT).fragmentId());
        for(var kind:ClaimComparison.Kind.values()){
            var current=video(owner,TEXT);var context=prior(owner,current.fragmentId());assertThat(context.items()).anyMatch(p->p.id()==historical.id());var relation=make(owner,current,context,kind);
            assertThat(relation.kind()).isEqualTo(kind.name());assertThat(relation.assessmentStatus()).isEqualTo("MODEL_CANDIDATE");assertThat(relation.basisStatus()).isEqualTo("CURRENT");
            assertThat(relation.a().fragmentId()).isNotEqualTo(relation.b().fragmentId());assertThat(relation.basisA().quote()).isEqualTo(TEXT);assertThat(relation.basisB().quote()).isEqualTo(TEXT);assertThat(relation.reviewedByUser()).isFalse();
        }
    }
    @Test void lookupIsOwnerScopedExcludesSameVideoHiddenAndStaleAndDisclosesLexicalFallback(){
        long owner=owner(),foreign=owner();var old=manual(owner,video(owner,TEXT).fragmentId());manual(foreign,video(foreign,TEXT).fragmentId());var current=video(owner,TEXT);manual(owner,current.fragmentId());
        var context=prior(owner,current.fragmentId());assertThat(context.retrieval()).isEqualTo("RECENT_LEXICAL_FALLBACK");assertThat(context.items()).extracting(ClaimComparison.Prior::id).containsExactly(old.id());
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'更新') WHERE fragment_id=?",old.fragmentId());assertThat(prior(owner,current.fragmentId()).items()).isEmpty();
        claims.revalidate(owner,old.id(),new ClaimService.Revision(old.revision()));var updated=claims.get(owner,old.id());claims.hide(owner,old.id(),new ClaimService.Revision(updated.revision()));assertThat(prior(owner,current.fragmentId()).items()).isEmpty();
    }
    @Test void hybridRecallLimitsVideosAndNeverTreatsUnrelatedRecentClaimsAsSemanticHits(){
        long owner=owner();var a=manual(owner,video(owner,TEXT).fragmentId());manual(owner,video(owner,TEXT).fragmentId());var current=video(owner,TEXT);
        var hit=new com.fragpicker.knowledge.search.SearchResponse.Hit(a.fragmentId(),"检索",null,java.time.LocalDate.now(),"摘要",List.of(),null,null,1,1,true,null);
        org.mockito.Mockito.when(search.hybridSegments(org.mockito.ArgumentMatchers.eq(owner),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.eq(1))).thenReturn(new com.fragpicker.knowledge.search.SearchResponse(List.of(hit),1));
        var context=prior(owner,current.fragmentId());assertThat(context.retrieval()).isEqualTo("HYBRID");assertThat(context.items()).extracting(ClaimComparison.Prior::id).containsExactly(a.id());
    }
    @Test void busySearchFallsBackWithoutRollingBackEvidenceSnapshot(){
        long owner=owner();var a=manual(owner,video(owner,TEXT).fragmentId());var current=video(owner,TEXT);
        org.mockito.Mockito.when(search.hybridSegments(org.mockito.ArgumentMatchers.eq(owner),org.mockito.ArgumentMatchers.any(),org.mockito.ArgumentMatchers.eq(1))).thenThrow(new com.fragpicker.common.api.ApiException(HttpStatus.TOO_MANY_REQUESTS,"SEARCH_BUSY","busy"));
        var context=prior(owner,current.fragmentId());assertThat(context.retrieval()).isEqualTo("SEARCH_UNAVAILABLE");assertThat(context.items()).extracting(ClaimComparison.Prior::id).containsExactly(a.id());
    }
    @Test void lateChangedPriorSkipsRelationWithoutLosingSuccessfulNewKnowledge(){
        long owner=owner();var old=manual(owner,video(owner,TEXT).fragmentId());var current=video(owner,TEXT);var context=prior(owner,current.fragmentId());
        claims.edit(owner,old.id(),edit(old,"在途修改",true,false));var l=lease(current);assertThat(enrich.complete(l,compared(context,ClaimComparison.Kind.AGREEMENT),"m",enrich.evidence(l),context)).isTrue();
        assertThat(comparisons.page(owner,current.fragmentId(),null,null,0,20,false).items()).isEmpty();assertThat(claims.page(owner,current.fragmentId(),null,0,20,false).items()).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT JSON_EXTRACT(claim_comparison_json,'$.staleInputsSkipped') FROM fragment_knowledge WHERE fragment_id=?",Integer.class,current.fragmentId())).isOne();
    }
    @Test void projectionFailureRollsBackSummaryClaimsSegmentsAndMetadataTogether(){
        long owner=owner();manual(owner,video(owner,TEXT).fragmentId());var current=video(owner,TEXT);var context=prior(owner,current.fragmentId());var l=lease(current);var evidence=enrich.evidence(l);
        jdbc.execute("CREATE TRIGGER reject_relation BEFORE INSERT ON claim_relations FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'");
        try{assertThatThrownBy(()->enrich.complete(l,compared(context,ClaimComparison.Kind.AGREEMENT),"m",evidence,context)).isInstanceOf(RuntimeException.class);}finally{jdbc.execute("DROP TRIGGER reject_relation");}
        assertThat(claims.page(owner,current.fragmentId(),null,0,20,false).items()).isEmpty();assertThat(jdbc.queryForObject("SELECT enriched_summary FROM fragment_knowledge WHERE fragment_id=?",String.class,current.fragmentId())).isNull();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_segments WHERE fragment_id=?",Integer.class,current.fragmentId())).isZero();
    }
    @Test void userCorrectionHideAndOriginalModelAssessmentSurviveRepeatedEnrichment(){
        long owner=owner();manual(owner,video(owner,TEXT).fragmentId());var current=video(owner,TEXT);var context=prior(owner,current.fragmentId());var relation=make(owner,current,context,ClaimComparison.Kind.APPARENT_CONFLICT);
        relation=comparisons.edit(owner,relation.id(),new ClaimRelationService.Edit(relation.revision(),ClaimComparison.Kind.COMPLEMENTARY,"用户核对：不同条件下互补",true,true));
        var l=lease(current);assertThat(enrich.complete(l,compared(context,ClaimComparison.Kind.DIRECT_CONFLICT),"m2",enrich.evidence(l),context)).isTrue();var kept=comparisons.get(owner,relation.id());
        assertThat(kept.revision()).isEqualTo(relation.revision());assertThat(kept.kind()).isEqualTo("COMPLEMENTARY");assertThat(kept.originalKind()).isEqualTo("APPARENT_CONFLICT");assertThat(kept.hidden()).isTrue();assertThat(kept.reviewedByUser()).isTrue();
        assertThat(comparisons.page(owner,current.fragmentId(),null,null,0,20,false).items()).isEmpty();assertThat(comparisons.page(owner,current.fragmentId(),null,null,0,20,true).items()).hasSize(1);
    }
    @Test void changedClaimOrEvidenceMakesRelationStaleAndPreventsReview(){
        long owner=owner();var old=manual(owner,video(owner,TEXT).fragmentId());var current=video(owner,TEXT);var relation=make(owner,current,prior(owner,current.fragmentId()),ClaimComparison.Kind.AGREEMENT);
        jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'变化') WHERE fragment_id=?",old.fragmentId());assertThat(comparisons.get(owner,relation.id()).basisStatus()).isEqualTo("STALE");
        assertThatThrownBy(()->comparisons.edit(owner,relation.id(),new ClaimRelationService.Edit(relation.revision(),ClaimComparison.Kind.AGREEMENT,"核对",true,false))).isInstanceOf(com.fragpicker.common.api.ApiException.class);
        var edited=comparisons.edit(owner,relation.id(),new ClaimRelationService.Edit(relation.revision(),ClaimComparison.Kind.INSUFFICIENT,"来源已变化，待重比",false,true));
        assertThatThrownBy(()->comparisons.edit(owner,relation.id(),new ClaimRelationService.Edit(relation.revision(),ClaimComparison.Kind.AGREEMENT,"旧版本",false,false))).isInstanceOf(com.fragpicker.common.api.ApiException.class);
        assertThat(edited.basisA().quote()).isEqualTo(TEXT);
    }
    @Test void changedUnmodifiedAutomaticBasisRefreshesButNeverMarksHumanReview(){
        long owner=owner();var old=manual(owner,video(owner,TEXT).fragmentId());var current=video(owner,TEXT);var relation=make(owner,current,prior(owner,current.fragmentId()),ClaimComparison.Kind.AGREEMENT);
        claims.edit(owner,old.id(),edit(old,"仅更新笔记也改变输入版本",true,false));assertThat(comparisons.get(owner,relation.id()).basisStatus()).isEqualTo("STALE");
        var context=prior(owner,current.fragmentId());var refreshed=make(owner,current,context,ClaimComparison.Kind.COMPLEMENTARY);
        assertThat(refreshed.id()).isEqualTo(relation.id());assertThat(refreshed.revision()).isEqualTo(relation.revision()+1);assertThat(refreshed.kind()).isEqualTo("COMPLEMENTARY");
        assertThat(refreshed.basisStatus()).isEqualTo("CURRENT");assertThat(refreshed.reviewedByUser()).isFalse();assertThat(refreshed.userModified()).isFalse();
    }
    @Test void boundedHistoryDoesNotExposeNotesAndSnapshotEndsBeforeModelWork(){
        long owner=owner();for(int i=0;i<10;i++)manual(owner,video(owner,TEXT).fragmentId());var current=video(owner,TEXT);var context=prior(owner,current.fragmentId());
        assertThat(context.items()).hasSize(8);assertThat(org.springframework.transaction.support.TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(context.prompt().toString()).doesNotContain("个人理解，非视频原文","sourceHash","fragmentId","userId");
        assertThat(comparisons.page(owner,current.fragmentId(),null,null,0,20,false).notExhaustive()).isTrue();
    }
    @Test void pagingVideoPairFilteringAndCascadeDeletionDoNotLeakOtherAccounts(){
        long owner=owner(),foreign=owner();var old=manual(owner,video(owner,TEXT).fragmentId());var a=video(owner,TEXT);var first=make(owner,a,prior(owner,a.fragmentId()),ClaimComparison.Kind.AGREEMENT);var b=video(owner,TEXT);make(owner,b,prior(owner,b.fragmentId()),ClaimComparison.Kind.COMPLEMENTARY);
        var page=comparisons.page(owner,null,null,null,0,1,false);assertThat(page.nextAfter()).isNotNull();assertThat(comparisons.page(owner,a.fragmentId(),old.fragmentId(),ClaimComparison.Kind.AGREEMENT,0,20,false).items()).extracting(ClaimRelationService.View::id).containsExactly(first.id());
        assertThat(comparisons.page(foreign,null,null,null,0,20,false).items()).isEmpty();assertThatThrownBy(()->comparisons.get(foreign,first.id())).isInstanceOf(com.fragpicker.common.api.ApiException.class);
        jdbc.update("DELETE FROM fragments WHERE id=?",a.fragmentId());assertThat(relationData.get(owner,first.id())).isNull();
    }
    @Test void databaseRejectsCrossOwnerClaimLinksAndDuplicateCanonicalPairs(){
        long owner=owner(),foreign=owner();manual(owner,video(owner,TEXT).fragmentId());var current=video(owner,TEXT);var relation=make(owner,current,prior(owner,current.fragmentId()),ClaimComparison.Kind.AGREEMENT);var other=manual(foreign,video(foreign,TEXT).fragmentId());
        assertThatThrownBy(()->jdbc.update("UPDATE claim_relations SET claim_b=? WHERE id=?",other.id(),relation.id())).isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
        assertThatThrownBy(()->jdbc.update("INSERT INTO claim_relations(user_id,claim_a,claim_b,basis_a,basis_b,kind,explanation,original_kind,original_explanation,model,algorithm_version,created_at,updated_at) SELECT user_id,claim_a,claim_b,basis_a,basis_b,kind,explanation,original_kind,original_explanation,model,algorithm_version,created_at,updated_at FROM claim_relations WHERE id=?",relation.id())).isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
    }
    @Test void forgedOutsideContextRelationIsRejectedRatherThanStored(){
        long owner=owner();manual(owner,video(owner,TEXT).fragmentId());var current=video(owner,TEXT);var context=prior(owner,current.fragmentId());var l=lease(current);var evidence=enrich.evidence(l);
        assertThatThrownBy(()->enrich.complete(l,compared(context,ClaimComparison.Kind.AGREEMENT),"m",evidence,ClaimComparison.Context.none())).isInstanceOf(IllegalArgumentException.class);
        assertThat(claims.page(owner,current.fragmentId(),null,0,20,false).items()).isEmpty();
    }
    @Test void actualHttpReadIsFreeScopedNoStoreAndWritesRequireCurrentRevision(){
        var credentials=Map.of("username","relation_http_"+UUID.randomUUID().toString().substring(0,8),"password","Integration-password-123");
        long owner=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class).getBody().path("id").asLong();owners.add(owner);manual(owner,video(owner,TEXT).fragmentId());var current=video(owner,TEXT);var relation=make(owner,current,prior(owner,current.fragmentId()),ClaimComparison.Kind.AGREEMENT);
        String token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();var headers=new HttpHeaders();headers.setBearerAuth(token);headers.setContentType(MediaType.APPLICATION_JSON);
        var read=http.exchange("/api/v1/claims/compare?fragmentId="+current.fragmentId(),HttpMethod.GET,new HttpEntity<>(headers),JsonNode.class);assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(read.getHeaders().getCacheControl()).isEqualTo("no-store");assertThat(read.getBody().path("items").size()).isOne();
        assertThat(http.getForEntity("/api/v1/claims/compare",JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        var body=new ClaimRelationService.Edit(relation.revision(),ClaimComparison.Kind.INSUFFICIENT,"需要核对更多条件",true,false);var path="/api/v1/claims/relations/"+relation.id();
        assertThat(http.exchange(path,HttpMethod.PUT,new HttpEntity<>(body,headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(http.exchange(path,HttpMethod.PUT,new HttpEntity<>(body,headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(http.exchange("/api/v1/claims/compare?limit=51",HttpMethod.GET,new HttpEntity<>(headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }
}

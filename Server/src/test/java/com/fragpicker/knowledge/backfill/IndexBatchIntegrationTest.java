package com.fragpicker.knowledge.backfill;

import com.fasterxml.jackson.databind.JsonNode;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.KnowledgeResultMapper;
import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import com.fragpicker.knowledge.index.*;
import com.fragpicker.user.*;
import dev.langchain4j.data.embedding.Embedding;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.*;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
class IndexBatchIntegrationTest {
    private static final String SCHEMA="fragpicker_batch_"+UUID.randomUUID().toString().replace("-","");
    private static final LocalDate DAY=LocalDate.of(2026,10,6);
    @Autowired IndexBatchService service;
    @Autowired IndexBatchMapper data;
    @Autowired IndexBackfillService backfills;
    @Autowired IndexBackfillMapper tasks;
    @Autowired IndexStore indexes;
    @Autowired JdbcTemplate jdbc;
    @Autowired UserAccountMapper users;
    @Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired PlatformTransactionManager transactions;
    @Autowired TestRestTemplate http;
    private final List<Long> owners=new ArrayList<>();
    private LocalEmbeddingService vectors;
    @DynamicPropertySource static void database(DynamicPropertyRegistry r){
        try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){
            s.execute("CREATE DATABASE "+SCHEMA+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        }catch(java.sql.SQLException e){throw new IllegalStateException(e);}
        String original=System.getenv("DB_TEST_URL");int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);
        r.add("spring.datasource.url",()->address.substring(0,address.lastIndexOf('/')+1)+SCHEMA+(q<0?"":original.substring(q)));
        r.add("spring.datasource.username",()->System.getenv("DB_TEST_USERNAME"));r.add("spring.datasource.password",()->System.getenv("DB_TEST_PASSWORD"));
        r.add("fragpicker.knowledge.index.enabled",()->false);r.add("fragpicker.integrations.chat.enabled",()->false);
    }
    @AfterAll static void drop()throws Exception{
        try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}
    }
    @BeforeEach void model(){vectors=mock(LocalEmbeddingService.class);when(vectors.embedDocuments(anyList())).thenAnswer(call->{
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();float[] unit=new float[512];unit[0]=1;
        List<String> docs=call.getArgument(0);return docs.stream().map(x->Embedding.from(unit.clone())).toList();
    });}
    @AfterEach void cleanup(){for(long id:owners)jdbc.update("DELETE FROM users WHERE id=?",id);}
    @Test void previewFreezesInclusiveDateSelectionAndCanonicalKeyWithoutEnqueue(){
        long owner=owner();var first=ready(owner,DAY);var last=ready(owner,DAY.plusDays(1));ready(owner,DAY.minusDays(1));ready(owner(),DAY);
        String key=UUID.randomUUID().toString();var selection=new IndexBatchService.Selection(DAY,DAY.plusDays(1),List.of(last.fragmentId(),first.fragmentId()));
        var preview=service.preview(owner,key,selection);
        assertThat(preview.state()).isEqualTo("DRAFT");assertThat(preview.counts().queued()).isEqualTo(2);
        assertThat(preview.estimatedAdditionalCloudCost()).isZero();assertThat(preview.estimatedDurationSeconds()).isNull();
        assertThat(backfills.list(owner,0,50).items()).isEmpty();verifyNoInteractions(vectors);
        assertThat(service.preview(owner,key,new IndexBatchService.Selection(DAY,DAY.plusDays(1),List.of(first.fragmentId(),last.fragmentId()))).id()).isEqualTo(preview.id());
        rejects(409,"IDEMPOTENCY_CONFLICT",()->service.preview(owner,key,new IndexBatchService.Selection(DAY,DAY,null)));
        var late=ready(owner,DAY);service.change(owner,preview.id(),"confirm",change(preview));service.reconcile(owner,preview.id());
        assertThat(service.items(owner,preview.id(),0,50).items()).extracting(IndexBatchMapper.DisplayItem::fragmentId).containsExactly(first.fragmentId(),last.fragmentId());
        assertThat(service.items(owner,preview.id(),0,50).items()).extracting(IndexBatchMapper.DisplayItem::fragmentId).doesNotContain(late.fragmentId());
    }
    @Test void sequentiallyRebuildsAndKeepsOldKnowledgeReadableWithActualLocalBge(){
        long owner=owner();var a=ready(owner,DAY);var b=ready(owner,DAY);var preview=preview(owner);confirm(owner,preview);
        service.reconcile(owner,preview.id());assertThat(backfills.list(owner,0,50).items()).hasSize(1);
        assertThat(jdbc.queryForList("SELECT status FROM fragments WHERE user_id=?",String.class,owner)).containsOnly("READY");
        assertThat(new IndexWorker(indexes,new LocalEmbeddingService()).runOnce()).isTrue();
        service.reconcile(owner,preview.id());assertThat(backfills.list(owner,0,50).items()).hasSize(2);
        assertThat(service.get(owner,preview.id()).counts().succeeded()).isEqualTo(1);
        assertThat(new IndexWorker(indexes,vectors).runOnce()).isTrue();service.reconcile(owner,preview.id());
        var done=service.get(owner,preview.id());assertThat(done.state()).isEqualTo("COMPLETED");assertThat(done.counts().succeeded()).isEqualTo(2);
        assertThat(jdbc.queryForList("SELECT model_id FROM fragment_indexes WHERE user_id=?",String.class,owner)).containsOnly(LocalEmbeddingService.MODEL_ID);
        service.reconcile(owner,preview.id());assertThat(backfills.list(owner,0,50).items()).hasSize(2);
        assertThat(a.fragmentId()).isNotEqualTo(b.fragmentId());
    }
    @Test void pauseResumeCancelFenceLateLeaseAndDoNotQueueRemaining(){
        long owner=owner();ready(owner,DAY);ready(owner,DAY);var p=preview(owner);confirm(owner,p);service.reconcile(owner,p.id());
        var lease=indexes.claim().orElseThrow();var running=service.get(owner,p.id());
        var paused=service.change(owner,p.id(),"pause",change(running));assertThat(paused.state()).isEqualTo("PAUSED");
        assertThat(tasks.get(owner,data.current(p.id()).taskId()).state()).isEqualTo("PAUSED");
        assertThat(indexes.complete(lease,List.of())).isFalse();
        service.reconcile(owner,p.id());assertThat(backfills.list(owner,0,50).items()).hasSize(1);
        var resumed=service.change(owner,p.id(),"resume",change(paused));assertThat(resumed.state()).isEqualTo("PENDING");
        rejects(409,"BATCH_CHANGED",()->service.change(owner,p.id(),"pause",change(running)));
        var cancelled=service.change(owner,p.id(),"cancel",change(resumed));assertThat(cancelled.counts().cancelled()).isEqualTo(2);
        assertThat(tasks.get(owner,backfills.list(owner,0,50).items().getFirst().id()).state()).isEqualTo("CANCELLED");
        service.reconcile(owner,p.id());assertThat(backfills.list(owner,0,50).items()).hasSize(1);
        assertThat(service.change(owner,p.id(),"cancel",change(resumed)).state()).isEqualTo("CANCELLED");
    }
    @Test void independentlyPausedOrCancelledChildIsNeverSilentlyRestarted(){
        long owner=owner();ready(owner,DAY);var p=preview(owner);confirm(owner,p);service.reconcile(owner,p.id());
        var child=tasks.get(owner,data.current(p.id()).taskId());
        backfills.change(owner,child.id(),"pause",new IndexBackfillService.Change(child.state(),child.revision()));
        service.reconcile(owner,p.id());assertThat(service.get(owner,p.id()).state()).isEqualTo("PAUSED");
        var latest=tasks.get(owner,child.id());backfills.change(owner,child.id(),"cancel",new IndexBackfillService.Change(latest.state(),latest.revision()));
        var held=service.get(owner,p.id());service.change(owner,p.id(),"resume",change(held));service.reconcile(owner,p.id());
        var done=service.get(owner,p.id());assertThat(done.state()).isEqualTo("COMPLETED_WITH_ERRORS");assertThat(done.counts().failed()).isEqualTo(1);
        assertThat(backfills.list(owner,0,50).items()).hasSize(1);
    }
    @Test void retriesOnlySelectedFailureAndSkipsAlreadySuccessfulItems(){
        long owner=owner();ready(owner,DAY);ready(owner,DAY);var p=preview(owner);confirm(owner,p);service.reconcile(owner,p.id());
        assertThat(new IndexWorker(indexes,vectors).runOnce()).isTrue();service.reconcile(owner,p.id());
        var failed=indexes.claim().orElseThrow();assertThat(indexes.fail(failed,"INDEX_MODEL_UNAVAILABLE",false)).isTrue();
        service.reconcile(owner,p.id());var done=service.get(owner,p.id());assertThat(done.counts().succeeded()).isEqualTo(1);assertThat(done.counts().failed()).isEqualTo(1);
        rejects(409,"BATCH_ITEM_NOT_RETRYABLE",()->service.retry(owner,p.id(),1,change(done)));
        var retry=service.retry(owner,p.id(),2,change(done));
        rejects(409,"BATCH_CHANGED",()->service.retry(owner,p.id(),2,change(done)));
        service.reconcile(owner,p.id());assertThat(new IndexWorker(indexes,vectors).runOnce()).isTrue();service.reconcile(owner,p.id());
        assertThat(service.get(owner,p.id()).state()).isEqualTo("COMPLETED");assertThat(service.get(owner,p.id()).counts().succeeded()).isEqualTo(2);
        assertThat(backfills.list(owner,0,50).items()).hasSize(3);assertThat(service.items(owner,p.id(),1,20).items().getFirst().attempt()).isEqualTo(1);
        assertThat(retry.state()).isEqualTo("PENDING");
    }
    @Test void skipsIneligibleAtPreviewAndRevalidatesDeletedOrNewlyBusySources(){
        long owner=owner();var a=ready(owner,DAY);var b=ready(owner,DAY);var c=ready(owner,DAY);var waiting=pending(owner,DAY);
        var p=preview(owner);assertThat(p.counts().queued()).isEqualTo(3);assertThat(p.counts().skipped()).isEqualTo(1);
        jdbc.update("DELETE FROM fragments WHERE id=?",a.fragmentId());
        var independent=backfills.create(owner,UUID.randomUUID().toString(),new IndexBackfillService.Create(b.fragmentId()));
        confirm(owner,p);service.reconcile(owner,p.id());service.reconcile(owner,p.id());service.reconcile(owner,p.id());
        assertThat(data.current(p.id()).fragmentId()).isEqualTo(c.fragmentId());
        assertThat(service.get(owner,p.id()).counts().skipped()).isEqualTo(3);
        var pages=service.items(owner,p.id(),0,2);assertThat(pages.nextAfter()).isEqualTo(2);
        assertThat(pages.items().getFirst().fragmentId()).isNull();assertThat(pages.items().getFirst().title()).isNull();
        assertThat(pages.items().getLast().reason()).isEqualTo("ACTIVE_TASK");
        assertThat(tasks.get(owner,independent.id()).state()).isEqualTo("PENDING");assertThat(waiting.fragmentId()).isPositive();
    }
    @Test void deletedActiveSourceDoesNotBlockNextAndOwnerDeletionCleansAllBatchData(){
        long owner=owner();var a=ready(owner,DAY);ready(owner,DAY);var p=preview(owner);confirm(owner,p);service.reconcile(owner,p.id());
        jdbc.update("DELETE FROM fragments WHERE id=?",a.fragmentId());service.reconcile(owner,p.id());
        assertThat(service.get(owner,p.id()).counts().skipped()).isEqualTo(1);assertThat(service.get(owner,p.id()).counts().active()).isEqualTo(1);
        jdbc.update("DELETE FROM users WHERE id=?",owner);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM index_backfill_items WHERE batch_id=?",Integer.class,p.id())).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM index_backfill_batches WHERE id=?",Integer.class,p.id())).isZero();
    }
    @Test void expiresPreviewAndRejectsInvalidRangesSelectionsAndForeignIds(){
        long owner=owner();ready(owner,DAY);var foreign=ready(owner(),DAY);var p=preview(owner);
        jdbc.update("UPDATE index_backfill_batches SET expires_at='2000-01-01' WHERE id=?",p.id());
        assertThat(service.get(owner,p.id()).previewExpired()).isTrue();
        rejects(409,"BATCH_PREVIEW_EXPIRED",()->confirm(owner,p));
        rejects(400,"INVALID_BATCH_RANGE",()->service.preview(owner,UUID.randomUUID().toString(),new IndexBatchService.Selection(DAY.plusDays(1),DAY,null)));
        rejects(400,"INVALID_BATCH_SELECTION",()->service.preview(owner,UUID.randomUUID().toString(),new IndexBatchService.Selection(DAY,DAY,List.of())));
        rejects(400,"INVALID_BATCH_SELECTION",()->service.preview(owner,UUID.randomUUID().toString(),new IndexBatchService.Selection(DAY,DAY,List.of(1L,1L))));
        rejects(404,"BATCH_SELECTION_NOT_FOUND",()->service.preview(owner,UUID.randomUUID().toString(),new IndexBatchService.Selection(DAY,DAY,List.of(foreign.fragmentId()))));
        assertThat(backfills.list(owner,0,50).items()).isEmpty();
    }
    @Test void onlyOneConfirmedBatchPerOwnerIncludingPausedAndConcurrentConfirmation()throws Exception{
        long owner=owner();ready(owner,DAY);var a=preview(owner);var b=preview(owner);
        var gate=new CountDownLatch(1);var pool=Executors.newFixedThreadPool(2);
        try{
            var one=pool.submit(()->{gate.await();return tryConfirm(owner,a);});var two=pool.submit(()->{gate.await();return tryConfirm(owner,b);});gate.countDown();
            assertThat(List.of(one.get(20,TimeUnit.SECONDS),two.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder("PENDING","BATCH_ALREADY_ACTIVE");
        }finally{pool.shutdownNow();}
        long active=data.active(owner);var current=service.get(owner,active);var paused=service.change(owner,active,"pause",change(current));
        var other=active==a.id()?b:a;rejects(409,"BATCH_ALREADY_ACTIVE",()->confirm(owner,other));
        service.change(owner,active,"cancel",change(paused));assertThat(confirm(owner,other).state()).isEqualTo("PENDING");
    }
    @Test void rollbackAndNewConsumerRecoverWithoutDuplicateChildTasks(){
        long owner=owner();ready(owner,DAY);var p=preview(owner);confirm(owner,p);
        new TransactionTemplate(transactions).executeWithoutResult(status->{service.reconcile(owner,p.id());status.setRollbackOnly();});
        assertThat(backfills.list(owner,0,50).items()).isEmpty();assertThat(service.get(owner,p.id()).state()).isEqualTo("PENDING");
        assertThat(new IndexBatchWorker(data,service).runOnce()).isTrue();
        assertThat(new IndexBatchWorker(data,service).runOnce()).isFalse();
        service.reconcile(owner,p.id());assertThat(backfills.list(owner,0,50).items()).hasSize(1);
        assertThat(service.get(owner,p.id()).counts().active()).isEqualTo(1);
    }
    @Test void transientEnqueueFailureRollsBackThenNewWorkerRecoversPersistedBatch(){
        long owner=owner();ready(owner,DAY);var p=preview(owner);confirm(owner,p);
        jdbc.execute("CREATE TRIGGER reject_batch_task BEFORE INSERT ON backfill_jobs FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='Test batch retry'");
        try{assertThat(new IndexBatchWorker(data,service).runOnce()).isTrue();}
        finally{jdbc.execute("DROP TRIGGER reject_batch_task");}
        assertThat(service.get(owner,p.id()).state()).isEqualTo("PENDING");assertThat(service.get(owner,p.id()).counts().queued()).isEqualTo(1);
        assertThat(service.get(owner,p.id()).errorCode()).isEqualTo("BATCH_INTERNAL_ERROR");
        assertThat(service.get(owner,p.id()).nextAttemptAt()).isAfter(data.now());
        assertThat(backfills.list(owner,0,50).items()).isEmpty();assertThat(new IndexBatchWorker(data,service).runOnce()).isFalse();
        jdbc.update("UPDATE index_backfill_batches SET due_at='2000-01-01' WHERE id=?",p.id());
        assertThat(new IndexBatchWorker(data,service).runOnce()).isTrue();assertThat(backfills.list(owner,0,50).items()).hasSize(1);
        assertThat(service.get(owner,p.id()).errorCode()).isNull();
        assertThat(service.get(owner,p.id()).counts().active()).isEqualTo(1);
    }
    @Test void zeroEligibleAndEmptyRangesFinishWithoutIndexingAndDraftCancelDoesNotStart(){
        long owner=owner();pending(owner,DAY);var p=preview(owner);
        var done=confirm(owner,p);assertThat(done.state()).isEqualTo("COMPLETED");assertThat(done.counts().skipped()).isEqualTo(1);
        var empty=service.preview(owner,UUID.randomUUID().toString(),new IndexBatchService.Selection(DAY.plusDays(1),DAY.plusDays(1),null));
        assertThat(confirm(owner,empty).counts().total()).isZero();
        ready(owner,DAY);var cancelled=preview(owner);service.change(owner,cancelled.id(),"cancel",change(cancelled));
        rejects(409,"BATCH_CHANGED",()->confirm(owner,cancelled));
        rejects(400,"INVALID_BATCH_CHANGE",()->service.change(owner,cancelled.id(),"cancel",null));
        service.reconcile(owner,cancelled.id());assertThat(backfills.list(owner,0,50).items()).isEmpty();verifyNoInteractions(vectors);
    }
    @Test void rejectsMoreThan1000WithoutTruncatingAndPaginatesBatches(){
        long owner=owner();var pending=pending(owner,DAY);
        // Cheap metadata-only historical records, no model calls and no background jobs.
        jdbc.batchUpdate("INSERT INTO fragments(user_id,source_url,source_hash,source_host,business_date,business_zone,status,created_at) VALUES(?,'https://b23.tv/test',?,'b23.tv',?,'Asia/Shanghai','QUEUED',UTC_TIMESTAMP(3))",
            new org.springframework.jdbc.core.BatchPreparedStatementSetter(){public int getBatchSize(){return 1000;}
                public void setValues(java.sql.PreparedStatement ps,int i)throws java.sql.SQLException{ps.setLong(1,owner);ps.setString(2,String.format("%064d",i));ps.setDate(3,java.sql.Date.valueOf(DAY));}});
        rejects(400,"BATCH_RANGE_TOO_LARGE",()->preview(owner));
        assertThat(service.list(owner,0,20).items()).isEmpty();
        jdbc.update("DELETE FROM fragments WHERE user_id=? AND source_hash=?",owner,String.format("%064d",999));
        var full=preview(owner);assertThat(full.counts().total()).isEqualTo(1000);assertThat(full.counts().skipped()).isEqualTo(1000);
        assertThat(service.items(owner,full.id(),0,50).items()).hasSize(50);
        assertThat(service.items(owner,full.id(),0,50).nextAfter()).isEqualTo(50);
        var selection=new IndexBatchService.Selection(DAY,DAY,List.of(pending.fragmentId()));
        var a=service.preview(owner,UUID.randomUUID().toString(),selection);var b=service.preview(owner,UUID.randomUUID().toString(),selection);
        assertThat(service.list(owner,full.id(),1).nextAfter()).isEqualTo(a.id());assertThat(service.list(owner,a.id(),1).items()).extracting(IndexBatchService.View::id).containsExactly(b.id());
    }
    @Test void realHttpRequiresConfirmationScopesOwnershipAndRetainsCompatibility(){
        var credentials=Map.of("username","batch_"+UUID.randomUUID().toString().substring(0,12).replace("-",""),"password","Integration-password-123");
        var registered=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class);assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long owner=registered.getBody().path("id").asLong();owners.add(owner);ready(owner,DAY);
        String token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();
        var h=new HttpHeaders();h.setBearerAuth(token);h.setContentType(MediaType.APPLICATION_JSON);h.set("Idempotency-Key",UUID.randomUUID().toString());
        String base="/api/v1/backfills/index-batches";
        var response=http.postForEntity(base+"/previews",new HttpEntity<>(Map.of("fromDate",DAY.toString(),"toDate",DAY.toString(),"userId",owner()),h),JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        long id=response.getBody().path("id").asLong();assertThat(response.getBody().path("counts").path("queued").asInt()).isEqualTo(1);
        assertThat(backfills.list(owner,0,20).items()).isEmpty();
        var confirmed=http.postForEntity(base+"/"+id+"/confirm",new HttpEntity<>(Map.of("expectedState","DRAFT","expectedRevision",0),h),JsonNode.class);
        assertThat(confirmed.getStatusCode()).isEqualTo(HttpStatus.OK);service.reconcile(owner,id);
        assertThat(backfills.list(owner,0,20).items()).hasSize(1);
        var foreign=preview(owner());
        assertThat(http.exchange(base+"/"+foreign.id(),HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.exchange(base+"/"+foreign.id()+"/items",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.postForEntity(base+"/"+foreign.id()+"/cancel",new HttpEntity<>(Map.of("expectedState","DRAFT","expectedRevision",0),h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.exchange(base+"?limit=0",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.getForEntity(base,JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(http.exchange(base+"/"+id+"/items?after=0&limit=20",HttpMethod.GET,new HttpEntity<>(h),JsonNode.class).getBody().toString()).doesNotContain("selectionJson","source_url","object_key");
    }
    private String tryConfirm(long owner,IndexBatchService.View p){try{return confirm(owner,p).state();}catch(ApiException e){return e.code();}}
    private static IndexBatchService.Change change(IndexBatchService.View v){return new IndexBatchService.Change(v.state(),v.revision());}
    private IndexBatchService.View preview(long owner){return service.preview(owner,UUID.randomUUID().toString(),new IndexBatchService.Selection(DAY,DAY,null));}
    private IndexBatchService.View confirm(long owner,IndexBatchService.View p){return service.change(owner,p.id(),"confirm",change(p));}
    private long owner(){var u=new UserAccount();String name="batch_"+UUID.randomUUID().toString().substring(0,15).replace("-","");
        u.setUsername(name);u.setUsernameNormalized(name);u.setPasswordHash("test-placeholder");users.insert(u);owners.add(u.getId());return u.getId();}
    private SubmissionResponse pending(long owner,LocalDate day){
        var item=submissions.submit(owner,UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID(),null));
        jdbc.update("UPDATE fragments SET business_date=? WHERE id=?",day,item.fragmentId());return item;
    }
    private SubmissionResponse ready(long owner,LocalDate day){
        var item=pending(owner,day);knowledge.insert(item.fragmentId(),owner,2000,"导数描述函数的瞬时变化率。", "[]");
        jdbc.update("UPDATE fragment_knowledge SET enriched_summary=summary,bullet_points=JSON_ARRAY('通过极限理解导数'),enrichment_model='fixture',enriched_at=UTC_TIMESTAMP(3) WHERE fragment_id=?",item.fragmentId());
        jdbc.update("UPDATE ingestion_jobs SET stage='INDEX_PENDING' WHERE id=?",item.jobId());
        jdbc.update("UPDATE fragments SET status='INDEX_PENDING' WHERE id=?",item.fragmentId());
        var lease=indexes.claim().orElseThrow();assertThat(lease.fragmentId()).isEqualTo(item.fragmentId());float[] unit=new float[512];unit[0]=1;
        indexes.complete(lease,List.of(new IndexedChunk(new TextChunk("TRANSCRIPT",0,0L,2000L,"导数描述函数的瞬时变化率。"),VectorCodec.encode(unit))));
        return item;
    }
    private static void rejects(int status,String code,Runnable action){assertThatThrownBy(action::run).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.status().value()).isEqualTo(status);assertThat(e.code()).isEqualTo(code);});}
}

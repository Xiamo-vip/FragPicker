package com.fragpicker.usage;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.ingestion.*;
import com.fragpicker.integration.chat.ChatModelProperties;
import com.fragpicker.knowledge.*;
import com.fragpicker.user.*;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class UsageIntegrationTest {
    private static final String SCHEMA="fragpicker_usage_"+UUID.randomUUID().toString().replace("-","");
    private static final String ANSWER="{\"summary\":\"理解变化率。\",\"points\":[\"导数来自极限。\"],\"categories\":[\"LEARNING\"],\"displayTitle\":\"导数课程\",\"introduction\":\"从极限理解变化率。\"}";
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final AtomicInteger CALLS=new AtomicInteger(),STATUS=new AtomicInteger(200);
    private static final AtomicReference<String> RESPONSE=new AtomicReference<>(),LAST_REQUEST=new AtomicReference<>();
    private static com.sun.net.httpserver.HttpServer PROVIDER;
    @Autowired UsageLedgerService ledger;
    @Autowired UsageGateway gateway;
    @Autowired UsageMapper data;
    @Autowired UserAccountMapper users;
    @Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired EnrichmentStore store;
    @Autowired ChatModel model;
    @Autowired ChatModelProperties chat;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired TestRestTemplate http;
    private final List<Long> owners=new ArrayList<>();
    private static synchronized com.sun.net.httpserver.HttpServer provider(){
        if(PROVIDER!=null)return PROVIDER;
        try{var server=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange->{CALLS.incrementAndGet();LAST_REQUEST.set(new String(exchange.getRequestBody().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
                byte[] bytes=RESPONSE.get().getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/json");
                exchange.sendResponseHeaders(STATUS.get(),bytes.length);try(var out=exchange.getResponseBody()){out.write(bytes);}});server.start();PROVIDER=server;return server;
        }catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    private static String reply(Integer input,Integer output,String answer){
        var node=JSON.createObjectNode().put("id","usage-fixture").put("object","chat.completion").put("created",1).put("model","usage-model");
        var choice=node.putArray("choices").addObject().put("index",0).put("finish_reason","stop");choice.putObject("message").put("role","assistant").put("content",answer);
        if(input!=null && output!=null)node.putObject("usage").put("prompt_tokens",input).put("completion_tokens",output).put("total_tokens",(long)input+output);
        return node.toString();
    }
    @DynamicPropertySource static void database(DynamicPropertyRegistry r){
        try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){
            s.execute("CREATE DATABASE "+SCHEMA+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
        }catch(java.sql.SQLException e){throw new IllegalStateException(e);}
        String original=System.getenv("DB_TEST_URL");int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);
        r.add("spring.datasource.url",()->address.substring(0,address.lastIndexOf('/')+1)+SCHEMA+(q<0?"":original.substring(q)));
        r.add("spring.datasource.username",()->System.getenv("DB_TEST_USERNAME"));r.add("spring.datasource.password",()->System.getenv("DB_TEST_PASSWORD"));
        r.add("fragpicker.integrations.chat.enabled",()->true);r.add("fragpicker.integrations.chat.base-url",()->"http://127.0.0.1:"+provider().getAddress().getPort());
        r.add("fragpicker.integrations.chat.api-key",()->"fixture-only-key");r.add("fragpicker.integrations.chat.model",()->"usage-model");r.add("fragpicker.integrations.chat.max-output-tokens",()->128);
        r.add("fragpicker.usage.pricing-model",()->"usage-model");r.add("fragpicker.usage.input-per-million",()->"1");r.add("fragpicker.usage.output-per-million",()->"2");r.add("fragpicker.usage.input-token-ceiling",()->32768);
        r.add("fragpicker.knowledge.enrichment.enabled",()->false);r.add("fragpicker.knowledge.index.enabled",()->false);
    }
    @BeforeEach void reset(){CALLS.set(0);STATUS.set(200);RESPONSE.set(reply(100,10,ANSWER));LAST_REQUEST.set(null);}
    @AfterEach void cleanup(){for(long owner:owners)jdbc.update("DELETE FROM users WHERE id=?",owner);}
    @AfterAll static void close()throws Exception{if(PROVIDER!=null)PROVIDER.stop(0);try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}}
    @Test void actualSdkHttpRecordsProviderTokensPinnedPriceAndElapsedWithoutSourceContent()throws Exception{
        long owner=owner();var source=source(owner);var answer=gateway.chat(owner,source.fragmentId(),request());assertThat(answer.aiMessage().text()).isEqualTo(ANSWER);
        var entry=entries(owner).getFirst();assertThat(entry.state()).isEqualTo("REPORTED");assertThat(entry.inputTokens()).isEqualTo(100L);assertThat(entry.outputTokens()).isEqualTo(10L);
        assertThat(entry.estimatedCost()).isEqualByComparingTo("0.00012000");assertThat(entry.elapsedMs()).isNotNegative();assertThat(entry.inputBytes()).isPositive();
        assertThat(JSON.readTree(LAST_REQUEST.get()).path("max_tokens").asInt()).isEqualTo(128);assertThat(CALLS.get()).isEqualTo(1);
        assertThat(json.writeValueAsString(entry)).doesNotContain("secret-note","source-private","fixture-only-key","Authorization");
        var summary=ledger.summary(owner,null,null);assertThat(summary.coveredPurposes()).containsExactly("ENRICHMENT","DIGEST","CHAT","CLAIM_COMPARE","REVIEW_GENERATE","FEYNMAN_FEEDBACK","ACTION_GENERATE");assertThat(summary.newRequestsOnly()).isTrue();
        assertThat(summary.days().getFirst().reportedInputTokens()).isEqualTo(100);assertThat(summary.days().getFirst().knownEstimatedCost()).isEqualByComparingTo("0.00012000");
    }
    @Test void dailyCallLimitIsAtomicAcrossConcurrentActualGatewayRequests()throws Exception{
        long owner=owner();var source=source(owner);setBudget(owner,1,null,false);
        var pool=Executors.newFixedThreadPool(2);var gate=new CountDownLatch(1);
        try{var a=pool.submit(()->{gate.await();return attempt(owner,source.fragmentId());});var b=pool.submit(()->{gate.await();return attempt(owner,source.fragmentId());});gate.countDown();
            assertThat(List.of(a.get(20,TimeUnit.SECONDS),b.get(20,TimeUnit.SECONDS))).containsExactlyInAnyOrder("REPORTED","AI_BUDGET_CALL_LIMIT");}
        finally{pool.shutdownNow();}
        assertThat(CALLS.get()).isEqualTo(1);assertThat(entries(owner)).hasSize(1);
    }
    @Test void unaffordableReservationStopsBeforeHttpAndMissingUsageDoesNotRefund() {
        long owner=owner();var source=source(owner);var reserve=ledger.budget(owner).currentQuote().perRequestReserve();
        setBudget(owner,10,reserve.divide(BigDecimal.valueOf(2)),false);
        denied("AI_BUDGET_COST_LIMIT",()->gateway.chat(owner,source.fragmentId(),request()));assertThat(CALLS.get()).isZero();assertThat(entries(owner)).isEmpty();
        setBudget(owner,10,reserve,false);RESPONSE.set(reply(null,null,ANSWER));gateway.chat(owner,source.fragmentId(),request());
        var entry=entries(owner).getFirst();assertThat(entry.state()).isEqualTo("UNKNOWN");assertThat(entry.inputTokens()).isNull();assertThat(entry.estimatedCost()).isNull();
        denied("AI_BUDGET_COST_LIMIT",()->gateway.chat(owner,source.fragmentId(),request()));assertThat(CALLS.get()).isEqualTo(1);
        assertThat(ledger.summary(owner,null,null).days().getFirst().heldReserve()).isEqualByComparingTo(reserve);
    }
    @Test void providerFailureRemainsReservedAndSdkDoesNotRetry() {
        long owner=owner();var source=source(owner);var reserve=ledger.budget(owner).currentQuote().perRequestReserve();setBudget(owner,10,reserve,false);
        STATUS.set(500);RESPONSE.set("{\"error\":{\"message\":\"fixture outage\",\"type\":\"server_error\"}}");
        assertThatThrownBy(()->gateway.chat(owner,source.fragmentId(),request())).isInstanceOf(RuntimeException.class);
        assertThat(CALLS.get()).isEqualTo(1);assertThat(entries(owner).getFirst().state()).isEqualTo("UNKNOWN");
        denied("AI_BUDGET_COST_LIMIT",()->gateway.chat(owner,source.fragmentId(),request()));assertThat(CALLS.get()).isEqualTo(1);
    }
    @Test void invalidAiJsonStillCountsTheActualReportedCall() {
        long owner=owner();var source=source(owner);RESPONSE.set(reply(100,10,"not-json"));
        var enricher=new KnowledgeEnricher(model,json);
        assertThatThrownBy(()->enricher.enrichEvidence(new KnowledgeSource("title",null,null,"original","[]"),List.of(),r->gateway.chat(owner,source.fragmentId(),r)))
            .isInstanceOf(EnrichmentFailure.class);
        assertThat(entries(owner).getFirst().state()).isEqualTo("REPORTED");assertThat(entries(owner).getFirst().estimatedCost()).isEqualByComparingTo("0.00012000");assertThat(CALLS.get()).isEqualTo(1);
    }
    @Test void overrunBlocksFurtherCallsUntilExplicitVersionedAcknowledgement() {
        long owner=owner();var source=source(owner);setBudget(owner,10,null,false);RESPONSE.set(reply(40000,10,ANSWER));gateway.chat(owner,source.fragmentId(),request());
        assertThat(entries(owner).getFirst().state()).isEqualTo("OVERRUN");assertThat(ledger.budget(owner).policy().blocked()).isTrue();
        denied("AI_BUDGET_OVERRUN_REVIEW",()->gateway.chat(owner,source.fragmentId(),request()));
        assertThatThrownBy(()->setBudget(owner,10,null,false)).isInstanceOfSatisfying(com.fragpicker.common.api.ApiException.class,e->assertThat(e.code()).isEqualTo("MODEL_BUDGET_ACK_REQUIRED"));
        setBudget(owner,10,null,true);RESPONSE.set(reply(100,10,ANSWER));gateway.chat(owner,source.fragmentId(),request());assertThat(CALLS.get()).isEqualTo(2);
    }
    @Test void changedPricingAndOversizedMoneyGuardDoNotSendRequests() {
        long owner=owner();var source=source(owner);setBudget(owner,10,null,false);
        jdbc.update("UPDATE model_budgets SET pricing_fingerprint=REPEAT('0',64) WHERE user_id=?",owner);
        denied("AI_BUDGET_PRICING_CHANGED",()->gateway.chat(owner,source.fragmentId(),request()));assertThat(CALLS.get()).isZero();
        setBudget(owner,10,new BigDecimal("1"),false);
        var huge=ChatRequest.builder().messages(SystemMessage.from("system"),UserMessage.from("x".repeat(40000))).build();
        denied("AI_BUDGET_INPUT_BOUND",()->gateway.chat(owner,source.fragmentId(),huge));assertThat(entries(owner)).isEmpty();
    }
    @Test void workerWaitsWithoutBurningRetriesAndBudgetChangeWakesOnlyOwner() {
        long owner=owner();var pending=pending(owner);long foreign=owner();var other=pending(foreign);setBudget(owner,0,null,false);setBudget(foreign,0,null,false);
        var worker=new EnrichmentWorker(store,new KnowledgeEnricher(model,json),"usage-model",gateway);
        assertThat(worker.runOnce()).isTrue();assertThat(worker.runOnce()).isTrue();assertThat(CALLS.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT knowledge_attempt_count FROM ingestion_jobs WHERE id=?",Integer.class,pending.jobId())).isZero();
        assertThat(jdbc.queryForObject("SELECT stage FROM ingestion_jobs WHERE id=?",String.class,pending.jobId())).isEqualTo("KNOWLEDGE_PENDING");
        var foreignDue=jdbc.queryForObject("SELECT next_attempt_at FROM ingestion_jobs WHERE id=?",LocalDateTime.class,other.jobId());
        setBudget(owner,1,null,false);assertThat(jdbc.queryForObject("SELECT next_attempt_at FROM ingestion_jobs WHERE id=?",LocalDateTime.class,other.jobId())).isEqualTo(foreignDue);
        assertThat(worker.runOnce()).isTrue();assertThat(CALLS.get()).isEqualTo(1);assertThat(entries(owner)).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT stage FROM ingestion_jobs WHERE id=?",String.class,pending.jobId())).isEqualTo("INDEX_PENDING");
        assertThat(jdbc.queryForObject("SELECT knowledge_attempt_count FROM ingestion_jobs WHERE id=?",Integer.class,pending.jobId())).isEqualTo(1);
    }
    @Test void accountingCheckpointFailureDoesNotRepeatPaidWork() {
        long owner=owner();var pending=pending(owner);var worker=new EnrichmentWorker(store,new KnowledgeEnricher(model,json),"usage-model",gateway);
        jdbc.execute("CREATE TRIGGER reject_usage_finish BEFORE UPDATE ON model_usage FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture accounting outage'");
        try{assertThat(worker.runOnce()).isTrue();}finally{jdbc.execute("DROP TRIGGER reject_usage_finish");}
        assertThat(CALLS.get()).isEqualTo(1);assertThat(entries(owner).getFirst().state()).isEqualTo("STARTED");
        assertThat(jdbc.queryForObject("SELECT stage FROM ingestion_jobs WHERE id=?",String.class,pending.jobId())).isEqualTo("INDEX_PENDING");assertThat(worker.runOnce()).isFalse();
    }
    @Test void staleWorkerLeaseIsRejectedBeforeAnyProviderRequest() {
        long owner=owner();var source=pending(owner);var lease=store.claim().orElseThrow();
        jdbc.update("UPDATE ingestion_jobs SET lease_expires_at='2000-01-01' WHERE id=?",source.jobId());
        denied("AI_BUDGET_LEASE_CHANGED",()->gateway.chat(lease,request()));
        assertThat(CALLS.get()).isZero();assertThat(entries(owner)).isEmpty();
        assertThat(store.defer(lease,"AI_BUDGET_LEASE_CHANGED",LocalDateTime.now(ZoneOffset.UTC).plusHours(1))).isFalse();
    }
    @Test void unpricedHistoryAndMixedCurrencyCannotBeSilentlyCountedAsFree() {
        long owner=owner();var source=source(owner);var ticket=ledger.admit(owner,source.fragmentId(),UUID.randomUUID().toString(),1);
        jdbc.update("UPDATE model_usage SET input_rate=NULL,output_rate=NULL,reserved_cost=NULL WHERE id=?",ticket.id());
        assertThatThrownBy(()->setBudget(owner,10,BigDecimal.ONE,false)).isInstanceOfSatisfying(com.fragpicker.common.api.ApiException.class,e->assertThat(e.code()).isEqualTo("MODEL_USAGE_UNPRICED_HISTORY"));
        long second=owner();var other=source(second);var foreignCurrency=ledger.admit(second,other.fragmentId(),UUID.randomUUID().toString(),1);
        jdbc.update("UPDATE model_usage SET currency='USD' WHERE id=?",foreignCurrency.id());
        assertThatThrownBy(()->setBudget(second,10,BigDecimal.ONE,false)).isInstanceOfSatisfying(com.fragpicker.common.api.ApiException.class,e->assertThat(e.code()).isEqualTo("MODEL_USAGE_CURRENCY_CHANGED"));
        assertThat(ledger.summary(second,null,null).days().getFirst().currency()).isEqualTo("USD");assertThat(CALLS.get()).isZero();
    }
    @Test void sourceDeletionDoesNotRefundBudgetAndAccountDeletionWinsLateCompletion() {
        long owner=owner();var source=source(owner);setBudget(owner,1,null,false);gateway.chat(owner,source.fragmentId(),request());
        jdbc.update("DELETE FROM fragments WHERE id=?",source.fragmentId());assertThat(entries(owner).getFirst().fragmentId()).isNull();
        var next=source(owner);denied("AI_BUDGET_CALL_LIMIT",()->gateway.chat(owner,next.fragmentId(),request()));
        long removed=owner();var removedSource=source(removed);var ticket=ledger.admit(removed,removedSource.fragmentId(),UUID.randomUUID().toString(),1);
        jdbc.update("DELETE FROM users WHERE id=?",removed);ledger.finish(removed,ticket.id(),100L,10L,1,null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE id=?",Integer.class,ticket.id())).isZero();
    }
    @Test void realHttpScopesUsageAndVersionedBudgetToCurrentUser() {
        var credentials=Map.of("username","usage_"+UUID.randomUUID().toString().replace("-","").substring(0,12),"password","Integration-password-123");
        var registered=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class);assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long owner=registered.getBody().path("id").asLong();owners.add(owner);var own=source(owner);gateway.chat(owner,own.fragmentId(),request());
        long foreign=owner();var hidden=source(foreign);gateway.chat(foreign,hidden.fragmentId(),request());
        String token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();var headers=new HttpHeaders();headers.setBearerAuth(token);headers.setContentType(MediaType.APPLICATION_JSON);
        var policy=http.exchange("/api/v1/usage/budget",HttpMethod.GET,new HttpEntity<>(headers),JsonNode.class);assertThat(policy.getHeaders().getCacheControl()).isEqualTo("no-store");
        var body=new HashMap<String,Object>();body.put("expectedRevision",0);body.put("enabled",true);body.put("dailyCallLimit",1);body.put("pricingFingerprint",policy.getBody().at("/currentQuote/fingerprint").asText());body.put("userId",foreign);
        assertThat(http.exchange("/api/v1/usage/budget",HttpMethod.PUT,new HttpEntity<>(body,headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(ledger.budget(owner).policy().enabled()).isTrue();assertThat(ledger.budget(foreign).policy().enabled()).isFalse();
        assertThat(http.exchange("/api/v1/usage/budget",HttpMethod.PUT,new HttpEntity<>(body,headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(http.exchange("/api/v1/usage/records/"+entries(foreign).getFirst().id(),HttpMethod.GET,new HttpEntity<>(headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(http.exchange("/api/v1/usage/records?limit=0",HttpMethod.GET,new HttpEntity<>(headers),JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(http.getForEntity("/api/v1/usage",JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(ledger.list(owner,null,null,0,1).items()).hasSize(1);
    }
    @Test void noProviderIoOccursInsideAccountingTransaction() {
        long owner=owner();var source=source(owner);var checked=mock(ChatModel.class);
        when(checked.chat(org.mockito.ArgumentMatchers.any(ChatRequest.class))).thenAnswer(call->{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();return model.chat((ChatRequest)call.getArgument(0));});
        new UsageGateway(ledger,chat,()->checked).chat(owner,source.fragmentId(),request());assertThat(entries(owner).getFirst().state()).isEqualTo("REPORTED");
    }
    @Autowired com.fragpicker.digest.DigestStore digestStore;
    @Autowired com.fragpicker.digest.DigestMapper digestJobs;
    @Autowired com.fragpicker.digest.DailyDigestGenerator digestGenerator;
    @Autowired com.fragpicker.digest.DigestReadService digestRead;
    private static final LocalDate DIGEST_DAY=LocalDate.of(2026,10,6);
    private static final LocalDateTime DIGEST_DUE=LocalDateTime.of(2026,1,1,0,0);
    private void digestSources(long owner,int count){
        for(int i=0;i<count;i++){
            var source=source(owner);knowledge.insert(source.fragmentId(),owner,2000,"source-private","[]");
            jdbc.update("UPDATE fragments SET status='READY',business_date=? WHERE id=?",DIGEST_DAY,source.fragmentId());
            jdbc.update("UPDATE fragment_knowledge SET enriched_summary='理解变化率',bullet_points=JSON_ARRAY('导数来自极限'),categories=JSON_ARRAY('LEARNING'),enriched_at=UTC_TIMESTAMP(3),enrichment_model='usage-model' WHERE fragment_id=?",source.fragmentId());
        }
    }
    private com.fragpicker.digest.DigestLease digestLease(long owner){
        digestStore.enqueue(owner,DIGEST_DAY,DIGEST_DUE,false);var lease=digestStore.claim().orElseThrow();digestStore.snapshot(lease);return lease;
    }
    private ChatModel digestModel(){
        var checked=mock(ChatModel.class);
        when(checked.chat(org.mockito.ArgumentMatchers.any(ChatRequest.class))).thenAnswer(call->{
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            var request=(ChatRequest)call.getArgument(0);
            var input=json.readTree(((UserMessage)request.messages().get(1)).singleText());long id=input.path("allowedSourceIds").get(0).asLong();
            String answer=json.writeValueAsString(Map.of("summary","导数与变化率","points",List.of(Map.of("text","导数描述变化率","sourceIds",List.of(id))),"categories",List.of("LEARNING"),"keywords",List.of("导数")));
            RESPONSE.set(reply(100,10,answer));return model.chat(request);
        });return checked;
    }
    private com.fragpicker.digest.DigestWorker digestWorker(){
        var checked=digestModel();return new com.fragpicker.digest.DigestWorker(digestStore,digestGenerator,model,chat,json,new UsageGateway(ledger,chat,()->checked));
    }
    @Test void digestBatchesMeterRealSdkResponsesAndCachedRebuildIsFreeOfNewCalls(){
        long owner=owner();digestSources(owner,9);digestStore.enqueue(owner,DIGEST_DAY,DIGEST_DUE,false);
        var worker=digestWorker();assertThat(worker.processNext()).isTrue();assertThat(CALLS.get()).isEqualTo(3);
        var rows=entries(owner);assertThat(rows).hasSize(3).allMatch(e->e.purpose().equals("DIGEST") && e.fragmentId()==null && e.digestId()!=null && e.state().equals("REPORTED"));
        assertThat(rows).allMatch(e->e.businessDate().equals(ledger.budget(owner).businessDate()) && !e.businessDate().equals(DIGEST_DAY));
        assertThat(digestJobs.day(owner,DIGEST_DAY).modelCalls()).isEqualTo(3);
        setBudget(owner,0,null,false);digestStore.enqueue(owner,DIGEST_DAY,DIGEST_DUE,true);
        assertThat(worker.processNext()).isTrue();assertThat(digestJobs.day(owner,DIGEST_DAY).status()).isEqualTo("READY");
        assertThat(CALLS.get()).isEqualTo(3);assertThat(entries(owner)).hasSize(3);
    }
    @Test void digestBudgetWaitResumesSameSnapshotAndCheckpointsWithoutChargingCachedLeaf(){
        long owner=owner(),other=owner();digestSources(owner,9);setBudget(owner,1,null,false);digestStore.enqueue(owner,DIGEST_DAY,DIGEST_DUE,false);
        var worker=digestWorker();assertThat(worker.processNext()).isTrue();var waiting=digestJobs.day(owner,DIGEST_DAY);
        assertThat(waiting.status()).isEqualTo("BUDGET_WAIT");assertThat(waiting.errorCode()).isEqualTo("AI_BUDGET_CALL_LIMIT");assertThat(waiting.inFlightHash()).isNull();
        assertThat(CALLS.get()).isEqualTo(1);assertThat(entries(owner)).hasSize(1);
        var view=digestRead.get(owner,DIGEST_DAY.toString());assertThat(view.status()).isEqualTo("WAITING");assertThat(view.nextRunAt()).isNotNull();
        assertThat(worker.processNext()).isFalse();
        digestSources(other,1);setBudget(other,0,null,false);digestStore.enqueue(other,DIGEST_DAY,DIGEST_DUE,false);assertThat(worker.processNext()).isTrue();
        var otherDue=jdbc.queryForObject("SELECT next_run_at FROM daily_digests WHERE user_id=?",LocalDateTime.class,other);
        setBudget(owner,3,null,false);
        assertThat(jdbc.queryForObject("SELECT next_run_at FROM daily_digests WHERE user_id=?",LocalDateTime.class,other)).isEqualTo(otherDue);
        assertThat(worker.processNext()).isTrue();var done=digestJobs.day(owner,DIGEST_DAY);
        assertThat(done.status()).isEqualTo("READY");assertThat(done.completedRevision()).isEqualTo(waiting.workingRevision());
        assertThat(done.completedSourceHash()).isEqualTo(waiting.workingSourceHash());assertThat(done.sourceCount()).isEqualTo(9);
        assertThat(CALLS.get()).isEqualTo(3);assertThat(entries(owner)).hasSize(3);assertThat(entries(other)).isEmpty();
    }
    @Test void enrichmentAndDigestShareOwnerDailyBudgetWithoutChargingDeniedCalls(){
        long owner=owner();var video=source(owner);setBudget(owner,1,null,false);gateway.chat(owner,video.fragmentId(),request());
        digestSources(owner,1);digestStore.enqueue(owner,DIGEST_DAY,DIGEST_DUE,false);var worker=digestWorker();assertThat(worker.processNext()).isTrue();
        assertThat(CALLS.get()).isEqualTo(1);assertThat(entries(owner)).hasSize(1);assertThat(digestJobs.day(owner,DIGEST_DAY).inFlightHash()).isNull();
        setBudget(owner,2,null,false);assertThat(worker.processNext()).isTrue();assertThat(CALLS.get()).isEqualTo(2);
        assertThat(entries(owner).stream().map(UsageMapper.Entry::purpose)).containsExactly("ENRICHMENT","DIGEST");
    }
    @Test void digestAdmissionFencesForeignExpiredAndAlreadyInFlightLeasesBeforeHttp(){
        long owner=owner(),foreign=owner();digestSources(owner,1);var lease=digestLease(owner);var checked=digestModel();var managed=new UsageGateway(ledger,chat,()->checked);
        var wrong=new com.fragpicker.digest.DigestLease(lease.id(),foreign,lease.date(),lease.revision(),lease.token());
        denied("AI_BUDGET_LEASE_CHANGED",()->managed.chat(wrong,"a".repeat(64),request()));assertThat(entries(foreign)).isEmpty();
        jdbc.update("UPDATE daily_digests SET lease_expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",lease.id());
        denied("AI_BUDGET_LEASE_CHANGED",()->managed.chat(lease,"a".repeat(64),request()));assertThat(CALLS.get()).isZero();assertThat(entries(owner)).isEmpty();
        var fresh=digestStore.claim().orElseThrow();
        // Admission commits its in-flight fence and usage row in one transaction, without provider I/O.
        var ticket=ledger.admitDigest(fresh,"b".repeat(64),UUID.randomUUID().toString(),10);
        assertThat(digestJobs.day(owner,DIGEST_DAY).inFlightHash()).isEqualTo("b".repeat(64));
        denied("AI_BUDGET_LEASE_CHANGED",()->managed.chat(fresh,"c".repeat(64),request()));
        assertThat(digestStore.defer(fresh,"AI_BUDGET_CALL_LIMIT",LocalDateTime.now(ZoneOffset.UTC).plusHours(1))).isFalse();
        assertThat(entries(owner)).hasSize(1);assertThat(ticket.state()).isEqualTo("STARTED");assertThat(CALLS.get()).isZero();
        jdbc.update("UPDATE daily_digests SET lease_expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND WHERE id=?",lease.id());
        assertThat(digestStore.claim()).isEmpty();assertThat(digestJobs.day(owner,DIGEST_DAY).errorCode()).isEqualTo("DIGEST_AI_UNCONFIRMED");
    }
    @Test void digestProviderFailureRetainsUsageReservationAndDoesNotAutoReplay(){
        long owner=owner();digestSources(owner,1);var reserve=ledger.budget(owner).currentQuote().perRequestReserve();setBudget(owner,10,reserve,false);
        STATUS.set(500);digestStore.enqueue(owner,DIGEST_DAY,DIGEST_DUE,false);var worker=digestWorker();assertThat(worker.processNext()).isTrue();
        var row=digestJobs.day(owner,DIGEST_DAY);assertThat(row.status()).isEqualTo("FAILED");assertThat(row.inFlightHash()).isNotNull();
        assertThat(CALLS.get()).isEqualTo(1);assertThat(entries(owner).getFirst().state()).isEqualTo("UNKNOWN");
        assertThat(worker.processNext()).isFalse();STATUS.set(200);digestStore.enqueue(owner,DIGEST_DAY,DIGEST_DUE,true);assertThat(worker.processNext()).isTrue();
        assertThat(digestJobs.day(owner,DIGEST_DAY).errorCode()).isEqualTo("AI_BUDGET_COST_LIMIT");assertThat(CALLS.get()).isEqualTo(1);
    }
    @Test void digestFenceWriteFailureRollsBackReservationAndCanResumeWithoutPaidReplay(){
        long owner=owner();digestSources(owner,1);digestStore.enqueue(owner,DIGEST_DAY,DIGEST_DUE,false);
        jdbc.execute("CREATE TRIGGER reject_digest_fence BEFORE UPDATE ON daily_digests FOR EACH ROW BEGIN IF NEW.in_flight_hash IS NOT NULL THEN SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'; END IF; END");
        var worker=digestWorker();try{
            assertThat(worker.processNext()).isTrue();assertThat(entries(owner)).isEmpty();assertThat(CALLS.get()).isZero();
            assertThat(digestJobs.day(owner,DIGEST_DAY).errorCode()).isEqualTo("AI_USAGE_UNAVAILABLE");assertThat(digestJobs.day(owner,DIGEST_DAY).inFlightHash()).isNull();
        }finally{jdbc.execute("DROP TRIGGER reject_digest_fence");}
        setBudget(owner,1,null,false);assertThat(worker.processNext()).isTrue();assertThat(CALLS.get()).isEqualTo(1);
        assertThat(entries(owner)).hasSize(1);assertThat(digestJobs.day(owner,DIGEST_DAY).status()).isEqualTo("READY");
    }
    @Test void digestDeletionKeepsAnonymousQuotaAndLateFinishCannotRecreateDeletedOwner(){
        long owner=owner();digestSources(owner,1);var lease=digestLease(owner);var ticket=ledger.admitDigest(lease,"d".repeat(64),UUID.randomUUID().toString(),10);
        jdbc.update("DELETE FROM daily_digests WHERE id=?",lease.id());ledger.finish(owner,ticket.id(),100L,10L,1,null);
        assertThat(entries(owner).getFirst().digestId()).isNull();assertThat(entries(owner).getFirst().state()).isEqualTo("REPORTED");setBudget(owner,1,null,false);
        denied("AI_BUDGET_CALL_LIMIT",()->gateway.chat(owner,source(owner).fragmentId(),request()));
        jdbc.update("DELETE FROM users WHERE id=?",owner);ledger.finish(owner,ticket.id(),100L,10L,1,null);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE id=?",Integer.class,ticket.id())).isZero();
    }
    @Test void emptyDigestHasNoAdmissionOrModelInteraction(){
        long owner=owner();setBudget(owner,0,null,false);digestStore.enqueue(owner,DIGEST_DAY,DIGEST_DUE,false);
        assertThat(digestWorker().processNext()).isTrue();assertThat(CALLS.get()).isZero();assertThat(entries(owner)).isEmpty();
        assertThat(digestJobs.day(owner,DIGEST_DAY).status()).isEqualTo("READY");
    }
    @Autowired com.fragpicker.knowledge.claim.ClaimService claimService;
    @Autowired com.fragpicker.knowledge.claim.ClaimRelationService claimComparisons;
    @Test void automaticComparisonSharesActualSdkCallAndOneUsageTicket() throws Exception {
        long owner=owner();String text="source-private：在数据量较小时，顺序扫描更合适。";var historical=source(owner);
        knowledge.insert(historical.fragmentId(),owner,2000,"source-private", "[]");
        knowledge.insertSentence(historical.fragmentId(),owner,0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,100,1500,text));
        jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",historical.fragmentId());
        var content=new com.fragpicker.knowledge.claim.ClaimContent("检索策略","顺序扫描更合适",List.of("在数据量较小时"),List.of(),"TRANSCRIPT",0,text);
        var prior=claimService.create(owner,new com.fragpicker.knowledge.claim.ClaimService.Create(historical.fragmentId(),content,"")).claim();
        var item=pending(owner);knowledge.insertSentence(item.fragmentId(),owner,0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,100,1500,text));
        var answer=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(ANSWER);answer.putArray("claims").add(json.valueToTree(content));
        var relation=answer.putArray("claimRelations").addObject();relation.put("newClaimIndex",0).put("priorClaimId",prior.id()).put("kind","AGREEMENT").put("explanation","相同适用条件下给出一致结论，仍需核对原文。").put("newQuote",text).put("priorQuote",text);
        RESPONSE.set(reply(100,10,answer.toString()));var worker=new EnrichmentWorker(store,new KnowledgeEnricher(model,json,false,true,true),chat.model(),gateway);
        assertThat(worker.runOnce()).isTrue();assertThat(CALLS.get()).isOne();assertThat(entries(owner)).hasSize(1);assertThat(entries(owner).getFirst().purpose()).isEqualTo("ENRICHMENT");
        assertThat(entries(owner).getFirst().inputTokens()).isEqualTo(100);var result=claimComparisons.page(owner,item.fragmentId(),historical.fragmentId(),null,0,20,false);
        assertThat(result.items()).hasSize(1);assertThat(result.items().getFirst().kind()).isEqualTo("AGREEMENT");assertThat(LAST_REQUEST.get()).contains("priorClaims");
    }
    @Test void optionalClaimsShareTheOneActualSdkEnrichmentRequestAndUsageTicket() throws Exception {
        long owner=owner();var item=pending(owner);String text="在数据量较小时，顺序扫描更合适。";
        knowledge.insertSentence(item.fragmentId(),owner,0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,100,1500,text));
        var answer=(com.fasterxml.jackson.databind.node.ObjectNode)json.readTree(ANSWER);
        var c=answer.putArray("claims").addObject();c.put("topic","检索策略").put("conclusion","顺序扫描更合适").put("sourceKind","TRANSCRIPT").put("sourceOrdinal",0).put("quote",text);
        c.putArray("conditions").add("在数据量较小时");c.putArray("examples");RESPONSE.set(reply(100,10,answer.toString()));
        var worker=new EnrichmentWorker(store,new KnowledgeEnricher(model,json,false,true),chat.model(),gateway);
        assertThat(worker.runOnce()).isTrue();assertThat(CALLS.get()).isEqualTo(1);assertThat(entries(owner)).hasSize(1);
        assertThat(entries(owner).getFirst().purpose()).isEqualTo("ENRICHMENT");assertThat(entries(owner).getFirst().inputTokens()).isEqualTo(100);
        var result=claimService.page(owner,item.fragmentId(),null,0,20,false);assertThat(result.items()).hasSize(1);
        assertThat(result.items().getFirst().evidence().quote()).isEqualTo(text);assertThat(result.items().getFirst().supportStatus()).isEqualTo("NOT_ASSESSED");
        assertThat(result.lastSampledRun().path("candidates").asInt()).isOne();
    }
    private String attempt(long owner,long source){try{gateway.chat(owner,source,request());return "REPORTED";}catch(UsageAdmissionFailure e){return e.code();}}
    private List<UsageMapper.Entry> entries(long owner){return ledger.list(owner,null,null,0,50).items();}
    private void setBudget(long owner,int calls,BigDecimal cost,boolean ack){var b=ledger.budget(owner);ledger.update(owner,new UsageLedgerService.Change(b.policy().revision(),true,calls,cost,b.currentQuote().fingerprint(),ack));}
    private long owner(){var u=new UserAccount();String name="usage_"+UUID.randomUUID().toString().replace("-","").substring(0,12);u.setUsername(name);u.setUsernameNormalized(name);u.setPasswordHash("test-placeholder");users.insert(u);owners.add(u.getId());return u.getId();}
    private SubmissionResponse source(long owner){return submissions.submit(owner,UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID(),"secret-note"));}
    private SubmissionResponse pending(long owner){var source=source(owner);knowledge.insert(source.fragmentId(),owner,2000,"source-private", "[]");jdbc.update("UPDATE ingestion_jobs SET stage='KNOWLEDGE_PENDING' WHERE id=?",source.jobId());jdbc.update("UPDATE fragments SET status='KNOWLEDGE_PENDING' WHERE id=?",source.fragmentId());return source;}
    private ChatRequest request(){return ChatRequest.builder().messages(SystemMessage.from("Return a JSON summary"),UserMessage.from("source-private")).build();}
    private static void denied(String code,Runnable action){assertThatThrownBy(action::run).isInstanceOfSatisfying(UsageAdmissionFailure.class,e->assertThat(e.code()).isEqualTo(code));}
}

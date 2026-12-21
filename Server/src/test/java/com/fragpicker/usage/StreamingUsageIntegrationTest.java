package com.fragpicker.usage;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.chat.*;
import com.fragpicker.chat.persistence.*;
import com.fragpicker.chat.turn.*;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.integration.chat.ChatModelProperties;
import com.fragpicker.knowledge.tool.HistoryToolFactory;
import com.fragpicker.user.*;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.*;
import dev.langchain4j.model.output.TokenUsage;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class StreamingUsageIntegrationTest {
    private static final String SCHEMA="fragpicker_stream_usage_"+UUID.randomUUID().toString().replace("-","");
    private static final ObjectMapper JSON=new ObjectMapper().findAndRegisterModules();
    private static final AtomicInteger CALLS=new AtomicInteger();
    private static final AtomicReference<String> MODE=new AtomicReference<>("TEXT");
    private static final AtomicReference<JsonNode> LAST_REQUEST=new AtomicReference<>();
    private static com.sun.net.httpserver.HttpServer SERVER;
    private static ExecutorService SERVER_THREADS;
    private static volatile CountDownLatch SENT=new CountDownLatch(1),RELEASE=new CountDownLatch(1);
    @Autowired UsageLedgerService ledger;
    @Autowired StreamingUsageGateway gateway;
    @Autowired StreamingChatModel model;
    @Autowired ChatTurnEngine engine;
    @Autowired ChatTurnStore turns;
    @Autowired ChatSessionService sessions;
    @Autowired UserAccountMapper users;
    @Autowired JdbcTemplate jdbc;
    @Autowired HistoryToolFactory tools;
    @Autowired TestRestTemplate http;
    private final List<Long> owners=new ArrayList<>();
    private static synchronized com.sun.net.httpserver.HttpServer provider(){
        if(SERVER!=null)return SERVER;
        try{
            SERVER=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            SERVER_THREADS=Executors.newCachedThreadPool();SERVER.setExecutor(SERVER_THREADS);
            SERVER.createContext("/",exchange->{
                CALLS.incrementAndGet();var request=JSON.readTree(exchange.getRequestBody().readAllBytes());LAST_REQUEST.set(request);String mode=MODE.get();
                if(mode.equals("ERROR")){
                    byte[] error="{\"error\":{\"message\":\"fixture provider error\"}}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(500,error.length);
                    try(var out=exchange.getResponseBody()){out.write(error);}return;
                }
                exchange.getResponseHeaders().set("Content-Type","text/event-stream");exchange.sendResponseHeaders(200,0);
                try(var out=exchange.getResponseBody()){
                    boolean tool=mode.equals("TOOL") && !request.path("messages").findValuesAsText("role").contains("tool");
                    var delta=JSON.createObjectNode().put("role","assistant");
                    if(tool){var call=delta.putArray("tool_calls").addObject().put("index",0).put("id","digest-call").put("type","function");
                        call.putObject("function").put("name","getDailyDigest").put("arguments","{\"date\":\"2026-10-06\"}");}
                    else delta.put("content","当天暂无资料。");
                    event(out,chunk(delta,null));out.flush();SENT.countDown();
                    if(mode.equals("BLOCK"))try{RELEASE.await(10,TimeUnit.SECONDS);}catch(InterruptedException e){Thread.currentThread().interrupt();}
                    event(out,chunk(JSON.createObjectNode(),tool?"tool_calls":"stop"));
                    if(!mode.equals("NO_USAGE")){
                        var usage=JSON.createObjectNode().put("id","stream-fixture").put("object","chat.completion.chunk").put("created",1).put("model","usage-model");
                        usage.putArray("choices");int input=mode.equals("OVERRUN")?40000:100;
                        usage.putObject("usage").put("prompt_tokens",input).put("completion_tokens",10).put("total_tokens",input+10);event(out,usage);
                    }
                    out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));out.flush();
                }catch(java.io.IOException disconnected){/* Expected when the actual SDK cancels its HTTP stream. */}
            });SERVER.start();return SERVER;
        }catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    private static JsonNode chunk(JsonNode delta,String finish){
        var body=JSON.createObjectNode().put("id","stream-fixture").put("object","chat.completion.chunk").put("created",1).put("model","usage-model");
        var c=body.putArray("choices").addObject().put("index",0);c.set("delta",delta);if(finish!=null)c.put("finish_reason",finish);return body;
    }
    private static void event(java.io.OutputStream out,JsonNode value)throws java.io.IOException{out.write(("data: "+value+"\n\n").getBytes(StandardCharsets.UTF_8));}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){
        String original=System.getenv("DB_TEST_URL"),user=System.getenv("DB_TEST_USERNAME"),password=System.getenv("DB_TEST_PASSWORD");
        try(var c=java.sql.DriverManager.getConnection(original,user,password);var s=c.createStatement()){s.execute("CREATE DATABASE "+SCHEMA+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");}catch(java.sql.SQLException e){throw new IllegalStateException(e);}
        int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);
        r.add("spring.datasource.url",()->address.substring(0,address.lastIndexOf('/')+1)+SCHEMA+(q<0?"":original.substring(q)));
        r.add("spring.datasource.username",()->user);r.add("spring.datasource.password",()->password);
        r.add("fragpicker.integrations.chat.enabled",()->true);r.add("fragpicker.integrations.chat.base-url",()->"http://127.0.0.1:"+provider().getAddress().getPort());
        r.add("fragpicker.integrations.chat.api-key",()->"fixture-only-key");r.add("fragpicker.integrations.chat.model",()->"usage-model");r.add("fragpicker.integrations.chat.max-output-tokens",()->128);
        r.add("fragpicker.integrations.chat.timeout",()->"10s");r.add("fragpicker.chat.turn.timeout",()->"10s");
        r.add("fragpicker.usage.pricing-model",()->"usage-model");r.add("fragpicker.usage.input-per-million",()->"1");r.add("fragpicker.usage.output-per-million",()->"2");r.add("fragpicker.usage.input-token-ceiling",()->32768);
        r.add("fragpicker.knowledge.enrichment.enabled",()->false);r.add("fragpicker.knowledge.index.enabled",()->false);
    }
    @BeforeEach void reset(){CALLS.set(0);MODE.set("TEXT");LAST_REQUEST.set(null);SENT=new CountDownLatch(1);RELEASE=new CountDownLatch(1);}
    @AfterEach void cleanup(){RELEASE.countDown();for(long owner:owners)jdbc.update("DELETE FROM users WHERE id=?",owner);}
    @AfterAll static void close()throws Exception{
        if(SERVER!=null)SERVER.stop(0);if(SERVER_THREADS!=null)SERVER_THREADS.shutdownNow();
        try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}
    }
    private long owner(){var u=new UserAccount();String n="stream_"+UUID.randomUUID().toString().replace("-","").substring(0,12);u.setUsername(n);u.setUsernameNormalized(n);u.setPasswordHash("fixture-placeholder");users.insert(u);owners.add(u.getId());return u.getId();}
    private StoredChatTurn ticket(long owner){long session=sessions.create(owner,UUID.randomUUID().toString(),new CreateSessionRequest("计量验证")).sessionId();return turns.begin(owner,session,UUID.randomUUID().toString(),"回顾资料").turn();}
    private List<UsageMapper.Entry> entries(long owner){return ledger.list(owner,null,null,0,50).items();}
    private void budget(long owner,int limit,java.math.BigDecimal cost){var b=ledger.budget(owner);ledger.update(owner,new UsageLedgerService.Change(b.policy().revision(),true,limit,cost,b.currentQuote().fingerprint(),false));}
    private ChatTurnResult stream(ChatTurnEngine worker,StoredChatTurn ticket,TurnCancellation cancellation,ChatTurnListener listener){return worker.stream(new CurrentUser(ticket.userId()),ticket,List.of(),ticket.question(),cancellation,listener);}
    private ChatRequest request(){return ChatRequest.builder().messages(SystemMessage.from("Answer briefly"),UserMessage.from("private-question")).build();}
    private ChatTurnEngine worker(StreamingChatModel provider,Duration timeout){var beans=new StaticListableBeanFactory();beans.addBean("stream",provider);return new ChatTurnEngine(beans.getBeanProvider(StreamingChatModel.class),tools,new ChatTurnProperties(timeout,2),gateway);}
    private static void code(Runnable action,String code){assertThatThrownBy(action::run).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo(code));}
    @Test void realSdkStreamingReportsUsageRequestsFinalUsageAndBoundsOutput()throws Exception{
        long owner=owner();var turn=ticket(owner);var deltas=new StringBuilder();
        var result=stream(engine,turn,new TurnCancellation(),new ChatTurnListener(){@Override public void delta(int round,String text){deltas.append(text);}});
        assertThat(turns.complete(turn,result)).isTrue();assertThat(result.answer()).isEqualTo("当天暂无资料。");assertThat(deltas.toString()).isEqualTo(result.answer());
        var row=entries(owner).getFirst();assertThat(row.purpose()).isEqualTo("CHAT");assertThat(row.chatTurnId()).isEqualTo(turn.id());assertThat(row.chatRound()).isZero();
        assertThat(row.state()).isEqualTo("REPORTED");assertThat(row.inputTokens()).isEqualTo(100);assertThat(row.outputTokens()).isEqualTo(10);assertThat(row.estimatedCost()).isEqualByComparingTo("0.00012000");
        assertThat(LAST_REQUEST.get().at("/stream_options/include_usage").asBoolean()).isTrue();assertThat(LAST_REQUEST.get().path("max_tokens").asInt()).isEqualTo(128);
        assertThat(CALLS.get()).isEqualTo(1);assertThat(JSON.writeValueAsString(row)).doesNotContain("private-question","fixture-only-key","当天暂无");
    }
    @Test void realToolContinuationMetersEachRoundAndBudgetCanStopOnlyTheNextRound(){
        long owner=owner();MODE.set("TOOL");var turn=ticket(owner);var result=stream(engine,turn,new TurnCancellation(),new ChatTurnListener(){});
        assertThat(result.modelRounds()).isEqualTo(2);assertThat(result.toolCalls()).isEqualTo(1);assertThat(CALLS.get()).isEqualTo(2);
        assertThat(entries(owner)).extracting(UsageMapper.Entry::chatRound).containsExactly(0,1);
        long limited=owner();budget(limited,1,null);var stopped=ticket(limited);
        code(()->stream(engine,stopped,new TurnCancellation(),new ChatTurnListener(){}),"AI_BUDGET_CALL_LIMIT");
        assertThat(entries(limited)).hasSize(1);assertThat(CALLS.get()).isEqualTo(3);
    }
    @Test void zeroQuotaConcurrentQuotaAndDuplicateRoundNeverProduceExtraHttp()throws Exception{
        long owner=owner();budget(owner,0,null);var denied=ticket(owner);code(()->stream(engine,denied,new TurnCancellation(),new ChatTurnListener(){}),"AI_BUDGET_CALL_LIMIT");assertThat(CALLS.get()).isZero();
        budget(owner,1,null);var a=ticket(owner);var b=ticket(owner);var gate=new CountDownLatch(1);
        try(var pool=Executors.newFixedThreadPool(2)){
            var one=pool.submit(()->{gate.await();try{stream(engine,a,new TurnCancellation(),new ChatTurnListener(){});return "OK";}catch(ApiException e){return e.code();}});
            var two=pool.submit(()->{gate.await();try{stream(engine,b,new TurnCancellation(),new ChatTurnListener(){});return "OK";}catch(ApiException e){return e.code();}});gate.countDown();
            assertThat(List.of(one.get(15,TimeUnit.SECONDS),two.get(15,TimeUnit.SECONDS))).containsExactlyInAnyOrder("OK","AI_BUDGET_CALL_LIMIT");
        }
        assertThat(CALLS.get()).isEqualTo(1);assertThat(entries(owner)).hasSize(1);
        budget(owner,10,null);var used=entries(owner).getFirst().chatTurnId().equals(a.id())?a:b;
        assertThatThrownBy(()->gateway.prepare(used,0,request())).isInstanceOfSatisfying(UsageAdmissionFailure.class,e->assertThat(e.code()).isEqualTo("AI_BUDGET_CHAT_ALREADY_STARTED"));assertThat(CALLS.get()).isEqualTo(1);
    }
    @Test void providerFailureAndMissingUsageKeepReservationWithoutRetry(){
        long owner=owner();var reserve=ledger.budget(owner).currentQuote().perRequestReserve();budget(owner,10,reserve);MODE.set("ERROR");
        code(()->stream(engine,ticket(owner),new TurnCancellation(),new ChatTurnListener(){}),"CHAT_PROVIDER_UNAVAILABLE");
        assertThat(CALLS.get()).isEqualTo(1);assertThat(entries(owner).getFirst().state()).isEqualTo("UNKNOWN");
        MODE.set("TEXT");code(()->stream(engine,ticket(owner),new TurnCancellation(),new ChatTurnListener(){}),"AI_BUDGET_COST_LIMIT");assertThat(CALLS.get()).isEqualTo(1);
        long missing=owner();MODE.set("NO_USAGE");var result=stream(engine,ticket(missing),new TurnCancellation(),new ChatTurnListener(){});assertThat(result.answer()).isNotBlank();
        assertThat(entries(missing).getFirst().state()).isEqualTo("UNKNOWN");assertThat(entries(missing).getFirst().estimatedCost()).isNull();
    }
    @Test void realSdkCancellationKeepsUnknownReservationAndStopsUiDelivery()throws Exception{
        long owner=owner();MODE.set("BLOCK");var turn=ticket(owner);var cancellation=new TurnCancellation();var delivered=new CountDownLatch(1);
        try(var pool=Executors.newSingleThreadExecutor()){
            var run=pool.submit(()->stream(engine,turn,cancellation,new ChatTurnListener(){@Override public void delta(int r,String t){delivered.countDown();}}));
            assertThat(delivered.await(5,TimeUnit.SECONDS)).isTrue();cancellation.cancel();
            assertThatThrownBy(()->run.get(5,TimeUnit.SECONDS)).hasCauseInstanceOf(ApiException.class);RELEASE.countDown();
        }
        assertThat(entries(owner).getFirst().state()).isEqualTo("UNKNOWN");assertThat(entries(owner).getFirst().reservedCost()).isPositive();assertThat(CALLS.get()).isEqualTo(1);
    }
    @Test void controlledLateUsageReconcilesOnceWithoutCompletingCancelledTurn()throws Exception{
        long owner=owner();var turn=ticket(owner);var captured=new AtomicReference<StreamingChatResponseHandler>();var ready=new CountDownLatch(1);var cancellation=new TurnCancellation();
        var controlled=mock(StreamingChatModel.class);doAnswer(call->{assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();captured.set(call.getArgument(1));ready.countDown();return null;}).when(controlled).chat(any(ChatRequest.class),any(StreamingChatResponseHandler.class));
        var worker=worker(controlled,Duration.ofSeconds(5));try(var pool=Executors.newSingleThreadExecutor()){
            var run=pool.submit(()->stream(worker,turn,cancellation,new ChatTurnListener(){}));assertThat(ready.await(3,TimeUnit.SECONDS)).isTrue();cancellation.cancel();assertThatThrownBy(()->run.get(3,TimeUnit.SECONDS)).hasCauseInstanceOf(ApiException.class);
        }
        turns.fail(turn,"CHAT_CANCELLED");assertThat(entries(owner).getFirst().state()).isEqualTo("UNKNOWN");
        captured.get().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("late answer")).tokenUsage(new TokenUsage(100,10)).build());
        assertThat(entries(owner).getFirst().state()).isEqualTo("REPORTED");assertThat(entries(owner).getFirst().reason()).isEqualTo("LATE_STREAM_USAGE");
        captured.get().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("duplicate")).tokenUsage(new TokenUsage(900,90)).build());
        assertThat(entries(owner).getFirst().inputTokens()).isEqualTo(100);assertThat(turns.get(owner,turn.sessionId(),turn.id()).state()).isEqualTo("FAILED");assertThat(CALLS.get()).isZero();
    }
    @Test void timeoutAndAccountDeletionDoNotRefundOrRecreateLedger(){
        long owner=owner();var turn=ticket(owner);var callback=new AtomicReference<StreamingChatResponseHandler>();var silent=mock(StreamingChatModel.class);
        doAnswer(c->{callback.set(c.getArgument(1));return null;}).when(silent).chat(any(ChatRequest.class),any(StreamingChatResponseHandler.class));
        code(()->stream(worker(silent,Duration.ofSeconds(1)),turn,new TurnCancellation(),new ChatTurnListener(){}),"CHAT_TIMEOUT");
        assertThat(entries(owner).getFirst().state()).isEqualTo("UNKNOWN");jdbc.update("DELETE FROM users WHERE id=?",owner);
        callback.get().onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from("late")).tokenUsage(new TokenUsage(100,10)).build());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE user_id=?",Integer.class,owner)).isZero();
    }
    @Test void revokedExpiredAndForeignTicketCannotReachProvider(){
        long owner=owner(),other=owner();var turn=ticket(owner);
        code(()->engine.stream(new CurrentUser(other),turn,List.of(),"问题",new TurnCancellation(),new ChatTurnListener(){}),"CHAT_INTERRUPTED");
        jdbc.update("UPDATE users SET token_version=token_version+1 WHERE id=?",owner);
        code(()->stream(engine,turn,new TurnCancellation(),new ChatTurnListener(){}),"AI_BUDGET_CHAT_CHANGED");
        var expired=ticket(other);jdbc.update("UPDATE chat_turns SET lease_expires_at=UTC_TIMESTAMP(3)-INTERVAL 1 SECOND,created_at=UTC_TIMESTAMP(3)-INTERVAL 2 SECOND WHERE id=?",expired.id());
        code(()->stream(engine,expired,new TurnCancellation(),new ChatTurnListener(){}),"AI_BUDGET_CHAT_CHANGED");
        assertThat(CALLS.get()).isZero();assertThat(entries(owner)).isEmpty();assertThat(entries(other)).isEmpty();
    }
    @Test void deletionKeepsQuotaAndRealProviderOverrunBlocksFollowingManagedCall(){
        long owner=owner();budget(owner,10,null);MODE.set("OVERRUN");var turn=ticket(owner);stream(engine,turn,new TurnCancellation(),new ChatTurnListener(){});
        assertThat(entries(owner).getFirst().state()).isEqualTo("OVERRUN");assertThat(ledger.budget(owner).policy().blocked()).isTrue();
        jdbc.update("DELETE FROM chat_sessions WHERE id=?",turn.sessionId());assertThat(entries(owner).getFirst().chatTurnId()).isNull();
        code(()->stream(engine,ticket(owner),new TurnCancellation(),new ChatTurnListener(){}),"AI_BUDGET_OVERRUN_REVIEW");assertThat(CALLS.get()).isEqualTo(1);
    }
    @Test void accountingCheckpointFailureDoesNotReplayPaidStreamOrDiscardValidAnswer(){
        long owner=owner();var turn=ticket(owner);
        jdbc.execute("CREATE TRIGGER reject_stream_finish BEFORE UPDATE ON model_usage FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT='fixture'");
        try{
            var result=stream(engine,turn,new TurnCancellation(),new ChatTurnListener(){});
            assertThat(result.answer()).isEqualTo("当天暂无资料。");assertThat(turns.complete(turn,result)).isTrue();
            assertThat(entries(owner).getFirst().state()).isEqualTo("STARTED");assertThat(CALLS.get()).isEqualTo(1);
        }finally{jdbc.execute("DROP TRIGGER reject_stream_finish");}
        assertThat(entries(owner)).hasSize(1);assertThat(CALLS.get()).isEqualTo(1);
    }
    @Test void actualAuthenticatedSseReplayDoesNotCallOrChargeAgain(){
        String name="stream_http_"+UUID.randomUUID().toString().replace("-","").substring(0,10);var credentials=Map.of("username",name,"password","Integration-password-123");
        var registered=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class);long owner=registered.getBody().path("id").asLong();owners.add(owner);
        String token=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class).getBody().path("accessToken").asText();
        long session=sessions.create(owner,UUID.randomUUID().toString(),new CreateSessionRequest("会话计量")).sessionId();
        var headers=new HttpHeaders();headers.setBearerAuth(token);headers.setContentType(MediaType.APPLICATION_JSON);headers.set("Idempotency-Key",UUID.randomUUID().toString());
        var body=new HttpEntity<>(Map.of("message","问题"),headers);String path="/api/v1/chat/sessions/"+session+"/messages";
        var first=http.exchange(path,HttpMethod.POST,body,String.class);assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(first.getBody()).contains("event:done");
        var replay=http.exchange(path,HttpMethod.POST,body,String.class);assertThat(replay.getBody()).contains("event:done","\"replayed\":true");
        assertThat(CALLS.get()).isEqualTo(1);assertThat(entries(owner)).hasSize(1);assertThat(entries(owner).getFirst().state()).isEqualTo("REPORTED");
        budget(owner,1,null);headers.set("Idempotency-Key",UUID.randomUUID().toString());
        var deniedBody=new HttpEntity<>(Map.of("message","问题"),headers);
        var denied=http.exchange(path,HttpMethod.POST,deniedBody,String.class);assertThat(denied.getBody()).contains("AI_BUDGET_CALL_LIMIT");
        var deniedReplay=http.exchange(path,HttpMethod.POST,deniedBody,String.class);assertThat(deniedReplay.getBody()).contains("event:failed");
        assertThat(CALLS.get()).isEqualTo(1);assertThat(entries(owner)).hasSize(1);
    }
}

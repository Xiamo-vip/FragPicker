package com.fragpicker.learning.report;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.chat.*;
import com.fragpicker.chat.persistence.*;
import com.fragpicker.chat.turn.*;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.integration.chat.ChatModelProperties;
import com.fragpicker.knowledge.tool.HistoryToolFactory;
import com.fragpicker.usage.StreamingUsageGateway;
import com.sun.net.httpserver.HttpServer;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.openai.OpenAiStreamingChatModel;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@Import(ReportInterpretationIntegrationTest.ProviderConfiguration.class)
class ReportInterpretationIntegrationTest extends PeriodicReportFixture {
    @Autowired HistoryToolFactory tools;@Autowired StreamingUsageGateway usage;@Autowired ChatTurnStore turns;@Autowired ChatSessionService sessions;
    private static HttpServer SERVER;private static final ObjectMapper JSON=new ObjectMapper().findAndRegisterModules();
    private static final AtomicInteger CALLS=new AtomicInteger();private static final AtomicReference<String> MODE=new AtomicReference<>();
    private static final AtomicReference<JsonNode> LAST=new AtomicReference<>();private static final AtomicReference<Throwable> FAILURE=new AtomicReference<>();
    private static volatile Runnable beforeAnswer=()->{};
    @TestConfiguration(proxyBeanMethods=false) static class ProviderConfiguration {
        @Bean @Primary ChatModelProperties reportInterpretationProvider(){return new ChatModelProperties(true,"http://127.0.0.1:"+port()+"/v1","fixture-only","report-interpretation-fixture",Duration.ofSeconds(10),4096);}
    }
    private static synchronized int port(){if(SERVER!=null)return SERVER.getAddress().getPort();try{
        SERVER=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);SERVER.createContext("/v1/chat/completions",x->{try{
            var body=JSON.readTree(x.getRequestBody());LAST.set(body);boolean invoke=CALLS.getAndIncrement()==0;var delta=JSON.createObjectNode();
            if(invoke){delta.put("role","assistant");var call=delta.putArray("tool_calls").addObject().put("index",0).put("id","structured-report").put("type","function");call.putObject("function").put("name","getPeriodicReport").put("arguments","{\"period\":\"MONTH\",\"date\":\"2024-01-01\",\"structured\":true}");}
            else {JsonNode response=null;for(var m:body.path("messages"))if(m.path("role").asText().equals("tool"))response=JSON.readTree(m.path("content").asText());assertThat(response).isNotNull();assertThat(response.path("report").path("status").asText()).isEqualTo("CURRENT");assertThat(response.path("interpretationContract").path("version").asText()).isEqualTo(ReportInterpretation.VERSION);
                var n=JSON.createObjectNode();var row=n.putArray("reports").addObject().put("reportId",response.path("report").path("reportId").asLong()).put("revision",response.path("report").path("reportRevision").asLong());row.putArray("observations").add("COLLECTIONS").add("REVIEWS").add("COLLECTED_REVIEW_RATIO");row.putArray("suggestions").add("PRACTICE_ONE");n.putArray("comparisons");
                String text=n.toString();if("FORGED".equals(MODE.get())){row.put("value",99999);text=n.toString();}if("PLAIN".equals(MODE.get()))text="我已经掌握了99%的知识。";beforeAnswer.run();delta.put("content",text);
            }
            x.getResponseHeaders().set("Content-Type","text/event-stream");x.sendResponseHeaders(200,0);try(var out=x.getResponseBody()){event(out,chunk(delta,null));event(out,chunk(JSON.createObjectNode(),invoke?"tool_calls":"stop"));var u=JSON.createObjectNode().put("id","fixture").put("object","chat.completion.chunk").put("created",1).put("model","report-interpretation-fixture");u.putArray("choices");u.putObject("usage").put("prompt_tokens",100).put("completion_tokens",20).put("total_tokens",120);event(out,u);out.write("data: [DONE]\n\n".getBytes(StandardCharsets.UTF_8));}
        }catch(Throwable e){FAILURE.set(e);x.close();}});SERVER.start();return SERVER.getAddress().getPort();
    }catch(java.io.IOException e){throw new IllegalStateException(e);}}
    @BeforeEach void providerReset(){CALLS.set(0);MODE.set("VALID");LAST.set(null);FAILURE.set(null);beforeAnswer=()->{};}
    @AfterAll static void providerStop(){if(SERVER!=null){SERVER.stop(0);SERVER=null;}}
    private F ready(){var f=fixture();time.set(Instant.parse("2024-02-01T00:00:00Z"));complete(f);return f;}
    @SuppressWarnings("unchecked") private ChatTurnEngine engine(){StreamingChatModel model=OpenAiStreamingChatModel.builder().baseUrl("http://127.0.0.1:"+port()+"/v1").apiKey("fixture-only").modelName("report-interpretation-fixture").timeout(Duration.ofSeconds(10)).logRequests(false).logResponses(false).build();ObjectProvider<StreamingChatModel> provider=mock(ObjectProvider.class);when(provider.getIfAvailable()).thenReturn(model);return new ChatTurnEngine(provider,tools,new ChatTurnProperties(Duration.ofSeconds(20),1),usage);}
    private StoredChatTurn ticket(F f){long session=sessions.create(f.owner(),key(),new CreateSessionRequest("结构化报告解读")).sessionId();return turns.begin(f.owner(),session,key(),"请结构化解读2024年1月月报").turn();}
    private void paidTwice(F f){assertThat(CALLS.get()).isEqualTo(2);assertThat(FAILURE.get()).isNull();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE user_id=? AND purpose='CHAT' AND state='REPORTED'",Long.class,f.owner())).isEqualTo(2);assertThat(count("review_events",f.owner())).isZero();assertThat(count("learning_events",f.owner())).isZero();assertThat(count("action_items",f.owner())).isZero();}
    @Test void productionChatMeterAndDurableStorePublishOnlyServerRenderedFacts(){var f=ready();var t=ticket(f);var deltas=new ArrayList<String>();var result=engine().stream(new CurrentUser(f.owner()),t,List.of(),t.question(),new TurnCancellation(),new ChatTurnListener(){@Override public void delta(int round,String text){deltas.add(text);}});assertThat(deltas).isEmpty();assertThat(result.answer()).contains("收藏 1 条视频","复习评分 0 次","可选建议（未执行）").doesNotContain("\"reports\"","private-","99%");assertThat(result.cards()).isEmpty();assertThat(turns.complete(t,result)).isTrue();var stored=turns.get(f.owner(),t.sessionId(),t.id());assertThat(stored.state()).isEqualTo("COMPLETED");assertThat(stored.answer()).isEqualTo(result.answer());assertThat(LAST.get().path("messages").get(0).path("content").asText()).contains("覆盖普通Markdown输出规则");paidTwice(f);}
    @Test void modelSuppliedValueIsRejectedAndCannotBePersistedAsSuccessfulAnswer(){var f=ready();var t=ticket(f);MODE.set("FORGED");assertThatThrownBy(()->engine().stream(new CurrentUser(f.owner()),t,List.of(),t.question(),new TurnCancellation(),new ChatTurnListener(){})).isInstanceOfSatisfying(ApiException.class,e->{assertThat(e.code()).isEqualTo("CHAT_REPORT_ANALYSIS_INVALID");assertThat(turns.fail(t,e.code())).isTrue();});assertThat(turns.get(f.owner(),t.sessionId(),t.id()).state()).isEqualTo("FAILED");assertThat(turns.get(f.owner(),t.sessionId(),t.id()).answer()).isNull();paidTwice(f);}
    @Test void plainOrCausalProseCannotBypassStructuredModeOrLeakThroughDeltas(){var f=ready();var t=ticket(f);MODE.set("PLAIN");var deltas=new ArrayList<String>();assertThatThrownBy(()->engine().stream(new CurrentUser(f.owner()),t,List.of(),t.question(),new TurnCancellation(),new ChatTurnListener(){@Override public void delta(int round,String text){deltas.add(text);}})).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_REPORT_ANALYSIS_INVALID"));assertThat(deltas).isEmpty();paidTwice(f);}
    @Test void validProtocolStillFailsWhenSourcesChangeBeforeFinalization(){var f=ready();var t=ticket(f);beforeAnswer=()->segments.remove(f.owner(),f.segment());assertThatThrownBy(()->engine().stream(new CurrentUser(f.owner()),t,List.of(),t.question(),new TurnCancellation(),new ChatTurnListener(){})).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_REPORT_CHANGED"));paidTwice(f);}
    @Test void noCurrentReportDoesNotActivateProtocolAndNoHiddenGenerationOccurs()throws Exception{long owner=owner();time.set(Instant.parse("2024-02-01T00:00:00Z"));var tool=tools.bind(new CurrentUser(owner));var response=tool.getPeriodicReport("MONTH","2024-01-01",true);assertThat(json.readTree(response).path("status").asText()).isEqualTo("NOT_CREATED");assertThat(tool.structuredReportInstructions()).isNull();assertThat(tool.finalizeAnswer("尚未创建，请先在报告页确认生成。")).contains("尚未创建");assertThat(count("periodic_reports",owner)).isZero();assertThat(count("model_usage",owner)).isZero();}
    @Test void structuredBooleanHasStrictTypeAndCannotBeInjectedAsText(){long owner=owner();var tool=tools.bind(new CurrentUser(owner));var r=tool.execute(dev.langchain4j.agent.tool.ToolExecutionRequest.builder().id("x").name("getPeriodicReport").arguments("{\"period\":\"MONTH\",\"structured\":\"true\"}").build());assertThat(r).contains("INVALID_TOOL_ARGUMENTS");assertThat(tool.calls()).isOne();assertThat(tool.structuredReportInstructions()).isNull();}
    private static JsonNode chunk(JsonNode delta,String finish){var n=JSON.createObjectNode().put("id","fixture").put("object","chat.completion.chunk").put("created",1).put("model","report-interpretation-fixture");var c=n.putArray("choices").addObject().put("index",0);c.set("delta",delta);if(finish==null)c.putNull("finish_reason");else c.put("finish_reason",finish);return n;}
    private static void event(java.io.OutputStream out,JsonNode n)throws java.io.IOException{out.write(("data: "+n+"\n\n").getBytes(StandardCharsets.UTF_8));out.flush();}
}

package com.fragpicker.knowledge.tool;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.chat.*;
import com.fragpicker.chat.persistence.*;
import com.fragpicker.chat.turn.*;
import com.fragpicker.ingestion.*;
import com.fragpicker.knowledge.*;
import com.fragpicker.knowledge.claim.*;
import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import com.fragpicker.knowledge.index.UnicodeChunker;
import com.fragpicker.user.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.*;
import static org.assertj.core.api.Assertions.*;

/** Real MySQL/auth binding/stream SDK; index vectors are deterministic fixtures, not a retrieval-quality test. */
@SpringBootTest
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
@DirtiesContext(classMode=DirtiesContext.ClassMode.AFTER_CLASS)
class LearningPlanToolIntegrationTest {
    private static final String SCHEMA="fragpicker_plan_tool_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="Redis 使用内存存储，字符串和哈希是常见的数据结构。";
    private static final ObjectMapper JSON=new ObjectMapper();

    private static final AtomicInteger CALLS=new AtomicInteger();
    private static final List<JsonNode> REQUESTS=Collections.synchronizedList(new ArrayList<>());
    private static com.sun.net.httpserver.HttpServer SERVER;
    @Autowired com.fragpicker.learning.plan.LearningPlanToolReader reader;
    @Autowired com.fragpicker.learning.plan.LearningPlanPreviewService previews;
    @Autowired com.fragpicker.learning.topic.TopicService topics;
    @Autowired com.fragpicker.knowledge.segment.SegmentService segments;
    @Autowired UserAccountMapper users;@Autowired SubmissionService submissions;@Autowired KnowledgeResultMapper knowledge;@Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;@Autowired HistoryToolFactory factory;@Autowired ChatTurnEngine engine;@Autowired ChatSessionService sessions;@Autowired ChatTurnStore turns;
    private final List<Long> owners=new ArrayList<>();
    private static synchronized int provider() {
        if(SERVER!=null)return SERVER.getAddress().getPort();
        try { SERVER=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
            SERVER.createContext("/",x->{
                CALLS.incrementAndGet();var request=JSON.readTree(x.getRequestBody());REQUESTS.add(request);
                JsonNode tool=null;for(var m:request.path("messages"))if(m.path("role").asText().equals("tool"))tool=m;
                var delta=JSON.createObjectNode().put("role","assistant");boolean invoke=tool==null;
                if(invoke){var call=delta.putArray("tool_calls").addObject().put("index",0).put("id","discover-topics").put("type","function");
                    call.putObject("function").put("name","buildLearningPlan").put("arguments",JSON.writeValueAsString(Map.of("topicQuery","Redis")));}
                else {var result=JSON.readTree(tool.path("content").asText());
                    if(result.path("status").asText().equals("TOPIC_SELECTION_REQUIRED")){
                        invoke=true;var call=delta.putArray("tool_calls").addObject().put("index",0).put("id","preview-plan").put("type","function");
                        call.putObject("function").put("name","buildLearningPlan").put("arguments",JSON.writeValueAsString(Map.of("topicId",result.path("items").get(0).path("id").asLong(),"goal","七天学习 Redis","days",7,"dailyMinutes",20,"startDate","2026-12-25")));
                    }else {var citation=result.path("citations").get(0);delta.put("content","这是七天每天二十分钟的资料计划草案，尚未保存；资料不足的日期已标明。\n第1天回看 Redis 片段 00:00–00:02，随后复述。"+(citation==null || citation.path("citation").isNull()?"":citation.path("citation").asText()));}}
                x.getResponseHeaders().set("Content-Type","text/event-stream");x.sendResponseHeaders(200,0);
                try(var out=x.getResponseBody()){
                    event(out,chunk(delta,null));event(out,chunk(JSON.createObjectNode(),invoke?"tool_calls":"stop"));
                    var usage=JSON.createObjectNode().put("id","fixture").put("object","chat.completion.chunk").put("created",1).put("model","plan-tool-fixture");usage.putArray("choices");
                    usage.putObject("usage").put("prompt_tokens",100).put("completion_tokens",10).put("total_tokens",110);event(out,usage);out.write("data: [DONE]\n\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            });SERVER.start();return SERVER.getAddress().getPort();
        }catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    private static JsonNode chunk(JsonNode delta,String finish){var n=JSON.createObjectNode().put("id","fixture").put("object","chat.completion.chunk").put("created",1).put("model","plan-tool-fixture");var c=n.putArray("choices").addObject().put("index",0);c.set("delta",delta);if(finish==null)c.putNull("finish_reason");else c.put("finish_reason",finish);return n;}
    private static void event(java.io.OutputStream out,JsonNode n)throws java.io.IOException {out.write(("data: "+n+"\n\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));out.flush();}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){
        String original=System.getenv("DB_TEST_URL");try(var c=java.sql.DriverManager.getConnection(original,System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("CREATE DATABASE "+SCHEMA+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");}catch(java.sql.SQLException e){throw new IllegalStateException(e);}
        int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);r.add("spring.datasource.url",()->address.substring(0,address.lastIndexOf('/')+1)+SCHEMA+(q<0?"":original.substring(q)));
        r.add("spring.datasource.username",()->System.getenv("DB_TEST_USERNAME"));r.add("spring.datasource.password",()->System.getenv("DB_TEST_PASSWORD"));
        r.add("fragpicker.integrations.chat.enabled",()->true);r.add("fragpicker.integrations.chat.base-url",()->"http://127.0.0.1:"+provider());r.add("fragpicker.integrations.chat.api-key",()->"fixture-only");r.add("fragpicker.integrations.chat.model",()->"plan-tool-fixture");r.add("fragpicker.integrations.chat.timeout",()->"10s");
    }
    @BeforeEach void reset(){CALLS.set(0);REQUESTS.clear();}
    @AfterEach void cleanup(){for(long owner:owners)jdbc.update("DELETE FROM users WHERE id=?",owner);}
    @AfterAll static void stop()throws Exception{if(SERVER!=null)SERVER.stop(0);try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}}
    private long owner(){var u=new UserAccount();String name="plantool_"+UUID.randomUUID().toString().substring(0,12);u.setUsername(name);u.setUsernameNormalized(name);u.setPasswordHash("fixture");users.insert(u);owners.add(u.getId());return u.getId();}
    record Source(long video,long segment,long topic){}
    private Source source(long owner,boolean indexed,boolean ocr){
        long v=submissions.submit(owner,UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID(),"private-fragment-note")).fragmentId();
        knowledge.insert(v,owner,3000,"原视频摘要","[]");if(!ocr)knowledge.insertSentence(v,owner,0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,0,2000,TEXT));
        jdbc.update("UPDATE fragment_knowledge SET categories=JSON_ARRAY('LEARNING'),display_title='Redis 原视频' WHERE fragment_id=?",v);jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",v);
        if(ocr){jdbc.update("INSERT INTO visual_jobs(fragment_id,user_id,source_sha256,status,due_at,created_at,updated_at) VALUES(?,?,?,'READY',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",v,owner,"a".repeat(64));
            jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(?,?,1000,?,'private-bucket','private-object-key',?,10,'OK',?,JSON_ARRAY())",v,owner,"a".repeat(64),"b".repeat(64),TEXT);}
        long segment=segments.save(owner,new com.fragpicker.knowledge.segment.SegmentService.Draft(v,0L,2500L,"private-segment-note")).id();
        if(indexed){jdbc.update("INSERT INTO fragment_indexes(fragment_id,user_id,model_id,chunker_version,dimensions,chunk_count,indexed_at) VALUES(?,?,?,?,512,1,UTC_TIMESTAMP(3))",v,owner,LocalEmbeddingService.MODEL_ID,UnicodeChunker.VERSION);
            jdbc.update("INSERT INTO fragment_index_chunks(fragment_id,user_id,ordinal,source_kind,source_ordinal,start_ms,end_ms,content,embedding) VALUES(?,?,0,?,?,?,?,?,?)",v,owner,ocr?"OCR":"TRANSCRIPT",ocr?1000:0,ocr?1000:0,ocr?1000:2000,TEXT,new byte[2048]);}
        var t=topics.create(owner,new com.fragpicker.learning.topic.TopicService.Create(UUID.randomUUID().toString(),"Redis专题 "+UUID.randomUUID(),"private-topic-description"));topics.add(owner,t.id(),v,new com.fragpicker.learning.topic.TopicService.Membership(t.revision()));return new Source(v,segment,t.id());
    }
    private com.fragpicker.learning.plan.LearningPlan.Request request(long topic){return new com.fragpicker.learning.plan.LearningPlan.Request(topic,"七天学习 Redis",7L,20L,LocalDate.of(2026,12,25),List.of(),List.of());}
    private String call(long owner,long topic)throws Exception{return factory.bind(new CurrentUser(owner)).execute(dev.langchain4j.agent.tool.ToolExecutionRequest.builder().id("preview").name("buildLearningPlan").arguments(json.writeValueAsString(request(topic))).build());}
    private void noLearningWrites(long owner){for(String table:List.of("learning_plans","learning_steps","learning_step_events","review_events","review_states","review_generation_jobs","backfill_jobs"))assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM "+table+" WHERE user_id=?",Long.class,owner)).as(table).isZero();}
    @Test void discoveredTopicsAreOwnedAndDoNotExposeDescriptionsOrHiddenDeletedTopics()throws Exception{
        long a=owner(),b=owner();var own=source(a,true,false);var foreign=source(b,true,false);var t=factory.bind(new CurrentUser(a));String response=t.execute(dev.langchain4j.agent.tool.ToolExecutionRequest.builder().name("buildLearningPlan").arguments("{\"topicQuery\":\"Redis\"}").build());
        assertThat(json.readTree(response).path("items")).hasSize(1);assertThat(response).contains("TOPIC_SELECTION_REQUIRED").doesNotContain("private-topic-description");assertThat(json.readTree(response).path("items").get(0).path("id").asLong()).isEqualTo(own.topic());
        topics.delete(a,own.topic(),topics.get(a,own.topic()).revision());assertThat(reader.topics(a,"Redis").items()).isEmpty();assertThat(reader.topics(b,"Redis").items()).extracting(com.fragpicker.learning.plan.LearningPlanToolReader.TopicChoice::id).containsExactly(foreign.topic());
    }
    @Test void previewProducesRealTimedCitationsWithoutSourceNotesMediaKeysOrWrites()throws Exception{
        long owner=owner();var s=source(owner,true,false);String text=call(owner,s.topic());var data=json.readTree(text);assertThat(data.path("status").asText()).isEqualTo("DRAFT_ONLY");assertThat(data.path("draft").path("request").path("topicId").asLong()).isEqualTo(s.topic());
        assertThat(data.path("draft").path("materials").get(0).path("evidence").get(0).path("text").asText()).isEqualTo(TEXT);assertThat(data.path("citations").get(0).path("citation").asText()).isEqualTo("[资料"+s.video()+"#0]");assertThat(text).doesNotContain("private-","videoMediaPath","embedding");noLearningWrites(owner);assertThat(CALLS.get()).isZero();
    }
    @Test void unindexedEvidenceIsARealDraftButNeverInventsAnIndexCitation()throws Exception{
        long owner=owner();var s=source(owner,false,false);var tool=factory.bind(new CurrentUser(owner));String data=tool.execute(dev.langchain4j.agent.tool.ToolExecutionRequest.builder().name("buildLearningPlan").arguments(json.writeValueAsString(request(s.topic()))).build());
        assertThat(data).contains(TEXT,"INDEX_EVIDENCE_UNAVAILABLE").doesNotContain("[资料");assertThat(tool.cards()).isEmpty();noLearningWrites(owner);
    }
    @Test void ocrCitationUsesFrameTimestampRatherThanSavedRangeOrTranscriptOrdinal(){
        long owner=owner();var s=source(owner,true,true);var result=reader.preview(owner,request(s.topic()));assertThat(result.cards()).singleElement().satisfies(c->{assertThat(c.match().sourceKind()).isEqualTo("OCR");assertThat(c.match().startMs()).isEqualTo(1000);assertThat(c.match().endMs()).isNull();});noLearningWrites(owner);
    }
    @Test void foreignOrDeletedTopicsAndDisabledAccountsCannotReadAnotherLibrary()throws Exception{
        long a=owner(),b=owner();var source=source(a,true,false);assertThat(call(b,source.topic())).contains("TOPIC_UNAVAILABLE").doesNotContain(TEXT);jdbc.update("UPDATE users SET enabled=FALSE WHERE id=?",a);assertThat(call(a,source.topic())).contains("SESSION_INVALID");assertThat(factory.bind(new CurrentUser(a)).execute(dev.langchain4j.agent.tool.ToolExecutionRequest.builder().name("buildLearningPlan").arguments("{\"topicQuery\":\"\"}").build())).contains("SESSION_INVALID");noLearningWrites(a);noLearningWrites(b);
    }
    @Test void corruptOrChangedIndexContextCannotSupplyATrustedCard(){
        long owner=owner();var s=source(owner,true,false);jdbc.update("UPDATE fragment_index_chunks SET content=CONCAT('未在原文中的上下文。',content) WHERE fragment_id=?",s.video());var result=reader.preview(owner,request(s.topic()));assertThat(result.draft().materials()).hasSize(1);assertThat(result.cards()).isEmpty();assertThat(result.citations()).extracting(com.fragpicker.learning.plan.LearningPlanToolReader.Citation::status).containsExactly("INDEX_EVIDENCE_UNAVAILABLE");
    }
    @Test void sourceChangesInvalidateDraftFingerprintAndNeverReuseOldQuote()throws Exception{
        long owner=owner();var s=source(owner,true,false);var before=reader.preview(owner,request(s.topic()));jdbc.update("UPDATE fragment_sentences SET content='当前来源已经修改' WHERE user_id=? AND fragment_id=?",owner,s.video());var after=reader.preview(owner,request(s.topic()));assertThat(after.draft().inputFingerprint()).isNotEqualTo(before.draft().inputFingerprint());assertThat(json.writeValueAsString(after.draft())).doesNotContain(TEXT);assertThat(after.cards()).isEmpty();noLearningWrites(owner);
    }
    @Test void citationLookupBoundIsExplicitWithoutDroppingActualPlanMaterials(){
        long owner=owner();var first=source(owner,true,false);for(int i=0;i<12;i++){var extra=source(owner,true,false);topics.add(owner,first.topic(),extra.video(),new com.fragpicker.learning.topic.TopicService.Membership(topics.get(owner,first.topic()).revision()));}
        var result=reader.preview(owner,request(first.topic()));assertThat(result.draft().materials()).hasSize(13);assertThat(result.citations()).hasSize(13);assertThat(result.cards()).hasSize(12);assertThat(result.citations().getLast().status()).isEqualTo("NOT_INCLUDED_TOOL_CITATION_LIMIT");noLearningWrites(owner);
    }
    @Test void streamingSdkDiscoversTopicBuildsDraftAndPersistsCitationWithoutSavingPlan()throws Exception{
        long owner=owner();var s=source(owner,true,false);source(owner(),true,false);long session=sessions.create(owner,UUID.randomUUID().toString(),new CreateSessionRequest("学习计划")).sessionId();var ticket=turns.begin(owner,session,UUID.randomUUID().toString(),"根据我的 Redis 专题制定七天计划，每天二十分钟，从2026-12-25开始").turn();
        var result=engine.stream(new CurrentUser(owner),ticket,List.of(),ticket.question(),new TurnCancellation(),new ChatTurnListener(){});
        assertThat(result.toolCalls()).isEqualTo(2);assertThat(result.modelRounds()).isEqualTo(3);assertThat(result.cards()).singleElement().satisfies(c->assertThat(c.fragmentId()).isEqualTo(s.video()));assertThat(CALLS.get()).isEqualTo(3);assertThat(turns.complete(ticket,result)).isTrue();assertThat(turns.get(owner,session,ticket.id()).cards()).hasSize(1);
        assertThat(REQUESTS.get(0).toString()).contains("buildLearningPlan","persisted=false");assertThat(REQUESTS.get(2).toString()).doesNotContain("private-fragment-note","private-segment-note","private-topic-description");assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE user_id=? AND purpose='CHAT'",Long.class,owner)).isEqualTo(3);noLearningWrites(owner);
    }
}

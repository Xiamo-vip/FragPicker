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
class SavedClaimToolIntegrationTest {
    private static final String SCHEMA="fragpicker_claim_tool_"+UUID.randomUUID().toString().replace("-","");
    private static final String TEXT="当数据量较小时，可以顺序扫描，例如十行数据。";
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final AtomicReference<long[]> SELECTED=new AtomicReference<>();
    private static final AtomicInteger CALLS=new AtomicInteger();
    private static final List<JsonNode> REQUESTS=Collections.synchronizedList(new ArrayList<>());
    private static com.sun.net.httpserver.HttpServer SERVER;
    @Autowired SavedClaimComparisonReader reader;@Autowired HistoryToolFactory factory;@Autowired ClaimService claims;
    @Autowired ClaimMapper claimData;@Autowired ClaimRelationMapper relationData;@Autowired ClaimRelationService relations;
    @Autowired UserAccountMapper users;@Autowired SubmissionService submissions;@Autowired KnowledgeResultMapper knowledge;@Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;@Autowired ChatTurnEngine engine;@Autowired ChatSessionService sessions;@Autowired ChatTurnStore turns;
    private final List<Long> owners=new ArrayList<>();
    private static synchronized int provider() {
        if(SERVER!=null)return SERVER.getAddress().getPort();
        try { SERVER=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
            SERVER.createContext("/",x->{
                CALLS.incrementAndGet();var request=JSON.readTree(x.getRequestBody());REQUESTS.add(request);
                JsonNode tool=null;for(var m:request.path("messages"))if(m.path("role").asText().equals("tool"))tool=m;
                var delta=JSON.createObjectNode().put("role","assistant");boolean invoke=tool==null;
                if(invoke){var ids=SELECTED.get();var call=delta.putArray("tool_calls").addObject().put("index",0).put("id","saved-comparison").put("type","function");
                    call.putObject("function").put("name","compareSavedClaims").put("arguments",JSON.writeValueAsString(Map.of("fragmentId",ids[0],"referenceId",ids[1])));}
                else {var result=JSON.readTree(tool.path("content").asText());var pair=result.path("items").get(0);
                    delta.put("content",pair==null?"没有有效的已保存比较。":"已保存记录标为互补候选，不是事实裁决。\n"+pair.path("a").path("quote").asText()+pair.path("a").path("citation").asText()+"\n"+pair.path("b").path("quote").asText()+pair.path("b").path("citation").asText());}
                x.getResponseHeaders().set("Content-Type","text/event-stream");x.sendResponseHeaders(200,0);
                try(var out=x.getResponseBody()){
                    event(out,chunk(delta,null));event(out,chunk(JSON.createObjectNode(),invoke?"tool_calls":"stop"));
                    var usage=JSON.createObjectNode().put("id","fixture").put("object","chat.completion.chunk").put("created",1).put("model","claim-tool-fixture");usage.putArray("choices");
                    usage.putObject("usage").put("prompt_tokens",100).put("completion_tokens",10).put("total_tokens",110);event(out,usage);out.write("data: [DONE]\n\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
            });SERVER.start();return SERVER.getAddress().getPort();
        }catch(java.io.IOException e){throw new IllegalStateException(e);}
    }
    private static JsonNode chunk(JsonNode delta,String finish){var n=JSON.createObjectNode().put("id","fixture").put("object","chat.completion.chunk").put("created",1).put("model","claim-tool-fixture");var c=n.putArray("choices").addObject().put("index",0);c.set("delta",delta);if(finish==null)c.putNull("finish_reason");else c.put("finish_reason",finish);return n;}
    private static void event(java.io.OutputStream out,JsonNode n)throws java.io.IOException {out.write(("data: "+n+"\n\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));out.flush();}
    @DynamicPropertySource static void properties(DynamicPropertyRegistry r){
        String original=System.getenv("DB_TEST_URL");try(var c=java.sql.DriverManager.getConnection(original,System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("CREATE DATABASE "+SCHEMA+" CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");}catch(java.sql.SQLException e){throw new IllegalStateException(e);}
        int q=original.indexOf('?');String address=q<0?original:original.substring(0,q);r.add("spring.datasource.url",()->address.substring(0,address.lastIndexOf('/')+1)+SCHEMA+(q<0?"":original.substring(q)));
        r.add("spring.datasource.username",()->System.getenv("DB_TEST_USERNAME"));r.add("spring.datasource.password",()->System.getenv("DB_TEST_PASSWORD"));
        r.add("fragpicker.integrations.chat.enabled",()->true);r.add("fragpicker.integrations.chat.base-url",()->"http://127.0.0.1:"+provider());r.add("fragpicker.integrations.chat.api-key",()->"fixture-only");r.add("fragpicker.integrations.chat.model",()->"claim-tool-fixture");r.add("fragpicker.integrations.chat.timeout",()->"10s");
    }
    @BeforeEach void reset(){CALLS.set(0);REQUESTS.clear();}
    @AfterEach void cleanup(){for(long owner:owners)jdbc.update("DELETE FROM users WHERE id=?",owner);}
    @AfterAll static void stop()throws Exception{if(SERVER!=null)SERVER.stop(0);try(var c=java.sql.DriverManager.getConnection(System.getenv("DB_TEST_URL"),System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));var s=c.createStatement()){s.execute("DROP DATABASE IF EXISTS "+SCHEMA);}}
    private long owner(){var u=new UserAccount();String name="claimtool_"+UUID.randomUUID().toString().substring(0,12);u.setUsername(name);u.setUsernameNormalized(name);u.setPasswordHash("fixture");users.insert(u);owners.add(u.getId());return u.getId();}
    private ClaimService.View source(long owner,boolean indexed,boolean ocr){
        var item=submissions.submit(owner,UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID(),"private-fragment-note"));long video=item.fragmentId();
        knowledge.insert(video,owner,3000,TEXT,"[]");knowledge.insertSentence(video,owner,0,new com.fragpicker.integration.tingwu.TingwuResult.Sentence("p","s",1,100,2000,TEXT));
        jdbc.update("UPDATE fragment_knowledge SET categories=JSON_ARRAY('LEARNING') WHERE fragment_id=?",video);jdbc.update("UPDATE fragments SET status='READY' WHERE id=?",video);
        jdbc.update("INSERT INTO fragment_video_metadata(fragment_id,user_id,title,author_name,video_url,parsed_at) VALUES(?,?,?,'测试作者','https://example.test/video',UTC_TIMESTAMP(3))",video,owner,"检索视频"+video);
        if(ocr){jdbc.update("INSERT INTO visual_jobs(fragment_id,user_id,source_sha256,status,due_at,created_at,updated_at) VALUES(?,?,?,'READY',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",video,owner,"a".repeat(64));
            jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(?,?,1000,?,'fixture','frame.jpg',?,10,'OK',?,JSON_ARRAY())",video,owner,"a".repeat(64),"b".repeat(64),TEXT);}
        var content=new ClaimContent("检索策略","可以顺序扫描",List.of("当数据量较小时"),List.of("例如十行数据"),ocr?"OCR":"TRANSCRIPT",ocr?1000:0,TEXT);
        var view=claims.create(owner,new ClaimService.Create(video,content,"private-claim-note")).claim();
        if(indexed){jdbc.update("INSERT INTO fragment_indexes(fragment_id,user_id,model_id,chunker_version,dimensions,chunk_count,indexed_at) VALUES(?,?,?,?,512,1,UTC_TIMESTAMP(3))",video,owner,LocalEmbeddingService.MODEL_ID,UnicodeChunker.VERSION);
            jdbc.update("INSERT INTO fragment_index_chunks(fragment_id,user_id,ordinal,source_kind,source_ordinal,start_ms,end_ms,content,embedding) VALUES(?,?,0,?,?,?,?,?,?)",video,owner,content.sourceKind(),content.sourceOrdinal(),ocr?1000:100,ocr?1000:2000,TEXT,new byte[2048]);}
        return view;
    }
    private long pair(long owner,ClaimService.View a,ClaimService.View b)throws Exception{
        String[] basis=new String[2];var sides=List.of(a,b);
        for(int i=0;i<2;i++){var v=sides.get(i);var row=claimData.get(owner,v.id());basis[i]=json.writeValueAsString(new ClaimRelationStore.Basis(row.id(),row.revision(),v.content(),row.startMs(),row.endMs(),row.sourceHash(),row.evidenceQuote()));}
        relationData.insert(owner,a.id(),b.id(),basis[0],basis[1],"COMPLEMENTARY","本机夹具：互补候选，不判定事实真伪。","fixture-model");return relationData.pair(owner,a.id(),b.id()).id();
    }
    @Test void readsOwnedCurrentPairsAndExactIndexCardsWithoutPrivateNotesOrTaskWrites()throws Exception{
        long o=owner();var a=source(o,true,false);var b=source(o,true,false);pair(o,a,b);var tool=factory.bind(new CurrentUser(o));String data=tool.compareSavedClaims(a.fragmentId(),b.fragmentId(),null);
        assertThat(data).contains("CURRENT_INDEX_MATCH","MODEL_CANDIDATE","NOT_ASSESSED").doesNotContain("private-fragment-note","private-claim-note","object_key","bucket");assertThat(tool.cards()).hasSize(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM claim_comparison_jobs",Integer.class)).isZero();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage",Integer.class)).isZero();assertThat(CALLS.get()).isZero();
    }
    @Test void hidesRelationsAndHiddenClaimsAndSkipsChangedEvidence()throws Exception{
        long o=owner();var a=source(o,true,false);var b=source(o,true,false);long id=pair(o,a,b);
        relations.edit(o,id,new ClaimRelationService.Edit(1L,ClaimComparison.Kind.INSUFFICIENT,"人工核对后隐藏",true,true));assertThat(reader.read(o,a.fragmentId(),null,null).items()).isEmpty();
        relations.edit(o,id,new ClaimRelationService.Edit(2L,ClaimComparison.Kind.INSUFFICIENT,"保留待核对",true,false));assertThat(reader.read(o,a.fragmentId(),null,null).items().getFirst().assessmentStatus()).isEqualTo("USER_CORRECTED");
        claims.hide(o,b.id(),new ClaimService.Revision(1L));var hidden=reader.read(o,a.fragmentId(),null,null);assertThat(hidden.items()).isEmpty();assertThat(hidden.hiddenExcluded()).isOne();
        jdbc.update("UPDATE knowledge_claims SET hidden=FALSE WHERE id=?",b.id());jdbc.update("UPDATE fragment_sentences SET content=CONCAT(content,'更新') WHERE fragment_id=?",a.fragmentId());var stale=reader.read(o,a.fragmentId(),null,null);assertThat(stale.items()).isEmpty();assertThat(stale.staleExcluded()).isOne();
    }
    @Test void rejectsForeignVideoIdsAndDoesNotExposeForeignRelations()throws Exception{
        long o=owner(),f=owner();var a=source(o,true,false);var b=source(f,true,false);var c=source(f,true,false);pair(f,b,c);
        assertThat(factory.bind(new CurrentUser(o)).compareSavedClaims(b.fragmentId(),null,null)).contains("CLAIM_SOURCE_NOT_FOUND");assertThat(factory.bind(new CurrentUser(o)).compareSavedClaims(a.fragmentId(),b.fragmentId(),null)).contains("CLAIM_SOURCE_NOT_FOUND");
        assertThat(reader.read(o,a.fragmentId(),null,null).items()).isEmpty();
    }
    @Test void missingIndexStillReturnsSavedRecordButNeverFabricatesMarker()throws Exception{
        long o=owner();var a=source(o,false,false);var b=source(o,true,false);pair(o,a,b);var tool=factory.bind(new CurrentUser(o));var result=json.readTree(tool.compareSavedClaims(a.fragmentId(),null,null));
        assertThat(result.path("items").get(0).path("a").path("citation").isNull()).isTrue();assertThat(tool.cards()).hasSize(1);assertThat(result.path("items").get(0).path("a").path("quote").asText()).isEqualTo(TEXT);
    }
    @Test void exactSourceOrdinalKindTimeAndFullTextAreRequiredDespiteMatchingOtherText()throws Exception{
        long o=owner();var a=source(o,true,false);var b=source(o,true,false);pair(o,a,b);
        for(String mutation:List.of("source_ordinal=1","source_kind='NOTE'","start_ms=101","content='不同文本'")){
            jdbc.update("UPDATE fragment_index_chunks SET "+mutation+" WHERE fragment_id=?",a.fragmentId());assertThat(reader.read(o,a.fragmentId(),null,null).items().getFirst().a().card()).isNull();
            jdbc.update("UPDATE fragment_index_chunks SET source_kind='TRANSCRIPT',source_ordinal=0,start_ms=100,content=? WHERE fragment_id=?",TEXT,a.fragmentId());
        }
        jdbc.update("UPDATE fragment_indexes SET model_id='different-model' WHERE fragment_id=?",a.fragmentId());assertThat(reader.read(o,a.fragmentId(),null,null).items().getFirst().a().card()).isNull();
    }
    @Test void anIndexWithUnverifiedContextCannotBecomeACitationEvenWhenQuoteStillMatches()throws Exception{
        long o=owner();var a=source(o,true,false);var b=source(o,true,false);pair(o,a,b);
        jdbc.update("UPDATE fragment_index_chunks SET content=CONCAT('未在原文中的上下文。',content) WHERE fragment_id=?",a.fragmentId());
        var result=reader.read(o,a.fragmentId(),null,null);assertThat(result.items()).hasSize(1);assertThat(result.items().getFirst().a().card()).isNull();assertThat(result.items().getFirst().b().card()).isNotNull();
    }
    @Test void ocrCitationsUseFrameCoordinatesNotSameTextTranscript()throws Exception{
        long o=owner();var a=source(o,true,true);var b=source(o,true,false);pair(o,a,b);var card=reader.read(o,a.fragmentId(),null,null).items().getFirst().a().card();
        assertThat(card.match().sourceKind()).isEqualTo("OCR");assertThat(card.match().startMs()).isEqualTo(1000);assertThat(card.match().endMs()).isNull();
    }
    @Test void boundIsTwoPairsAndEmptyOrDeletedDataDoesNotImplyNoConflict()throws Exception{
        long o=owner();var a=source(o,true,false);for(int i=0;i<3;i++)pair(o,a,source(o,true,false));var result=reader.read(o,a.fragmentId(),null,null);assertThat(result.items()).hasSize(2);assertThat(result.hasMore()).isTrue();
        jdbc.update("DELETE FROM fragments WHERE id=?",a.fragmentId());assertThat(factory.bind(new CurrentUser(o)).compareSavedClaims(a.fragmentId(),null,null)).contains("CLAIM_SOURCE_NOT_FOUND");
    }
    @Test void realMeteredStreamingSdkUsesToolThenPersistsBothCitationsWithoutStartingComparison()throws Exception{
        long o=owner();var a=source(o,true,false);var b=source(o,true,false);pair(o,a,b);SELECTED.set(new long[]{a.fragmentId(),b.fragmentId()});
        long session=sessions.create(o,UUID.randomUUID().toString(),new CreateSessionRequest("观点核对")).sessionId();var ticket=turns.begin(o,session,UUID.randomUUID().toString(),"比较这两个视频的已保存观点").turn();
        var result=engine.stream(new CurrentUser(o),ticket,List.of(),ticket.question(),new TurnCancellation(),new ChatTurnListener(){});
        assertThat(result.cards()).hasSize(2);assertThat(result.toolCalls()).isOne();assertThat(result.modelRounds()).isEqualTo(2);assertThat(CALLS.get()).isEqualTo(2);assertThat(turns.complete(ticket,result)).isTrue();
        var stored=turns.get(o,session,ticket.id());assertThat(stored.cards()).hasSize(2);assertThat(stored.answer()).contains("互补候选");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE user_id=? AND purpose='CHAT'",Integer.class,o)).isEqualTo(2);assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM model_usage WHERE user_id=? AND purpose='CLAIM_COMPARE'",Integer.class,o)).isZero();assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM claim_comparison_jobs",Integer.class)).isZero();
        assertThat(REQUESTS.get(1).toString()).doesNotContain("private-claim-note","private-fragment-note");
    }
}

package com.fragpicker.knowledge.tool;

import com.fragpicker.knowledge.search.*;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.chat.turn.*;
import com.fragpicker.common.api.ApiException;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.*;
import org.springframework.beans.factory.ObjectProvider;
import java.util.concurrent.atomic.AtomicInteger;
import java.time.Duration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fragpicker.ingestion.SubmissionRequest;
import com.fragpicker.ingestion.SubmissionService;
import com.fragpicker.knowledge.KnowledgeResultMapper;
import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import com.fragpicker.knowledge.index.*;
import dev.langchain4j.data.embedding.Embedding;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
@EnabledIfEnvironmentVariable(named="RUN_RERANK_HTTP",matches="1")
class UnifiedKnowledgeToolIntegrationTest {
    @Autowired HistoryToolFactory tools;
    @Autowired ToolKnowledgeSearch reader;
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired IndexStore indexes;
    @MockitoBean LocalEmbeddingService embeddings;
    @MockitoBean com.fragpicker.integration.visual.VisualClient visual;
    private static final float[] UNIT=new float[512]; static { UNIT[0]=1; }
    private final List<Long> owners=new ArrayList<>();
    private static final String QUERY="Java 怎么确保异常发生后也关闭文件？";
    private static final String ANSWER="try-with-resources 在语句结束时自动关闭资源，包括发生异常的情况。";
    @DynamicPropertySource static void settings(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",()->System.getenv("DB_TEST_URL"));
        r.add("spring.datasource.username",()->System.getenv("DB_TEST_USERNAME"));
        r.add("spring.datasource.password",()->System.getenv("DB_TEST_PASSWORD"));
        r.add("fragpicker.knowledge.search.rerank.enabled",()->true);
        r.add("fragpicker.knowledge.search.rerank.endpoint",()->System.getenv("RERANK_TEST_URL"));
        r.add("fragpicker.knowledge.search.rerank.token",()->System.getenv("MEDIA_WORKER_TOKEN"));
        r.add("fragpicker.knowledge.search.rerank.timeout",()->"3s");
        r.add("fragpicker.integrations.visual.enabled",()->true);
        r.add("fragpicker.integrations.visual.semantic",()->true);
        r.add("fragpicker.integrations.visual.endpoint",()->"http://127.0.0.1:1");
        r.add("fragpicker.integrations.visual.token",()->"test-local-only");
    }
    @BeforeEach void vectors() {
        when(embeddings.embedQuery(anyString())).thenReturn(Embedding.from(UNIT));
        when(embeddings.embedDocument(anyString())).thenReturn(Embedding.from(UNIT));
        when(visual.embedText(anyString())).thenReturn(new com.fragpicker.integration.visual.VisualClient.Embedding(
                com.fragpicker.integration.visual.VisualClient.Status.OK,"fixture-clip",UNIT));
    }
    @AfterEach void cleanup() { for (long owner:owners) jdbc.update("DELETE FROM users WHERE id=?",owner); }
    private record Owner(long id,String token) {}
    private Owner login() {
        var credentials=Map.of("username","rerank_"+UUID.randomUUID().toString().replace("-","").substring(0,16),"password","Integration-password-123");
        var registered=http.postForEntity("/api/v1/auth/register",credentials,JsonNode.class);
        assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id=registered.getBody().path("id").asLong(); owners.add(id);
        var logged=http.postForEntity("/api/v1/auth/login",credentials,JsonNode.class);
        assertThat(logged.getStatusCode()).isEqualTo(HttpStatus.OK);
        return new Owner(id,logged.getBody().path("accessToken").asText());
    }
    private long video(Owner owner,String text,String host) {
        var item=submissions.submit(owner.id(),UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID()+"/",null));
        long id=item.fragmentId();
        jdbc.update("UPDATE fragments SET source_host=?,status='INDEX_PENDING',business_date='2026-10-06' WHERE id=?",host,id);
        jdbc.update("UPDATE ingestion_jobs SET stage='INDEX_PENDING' WHERE id=?",item.jobId());
        knowledge.insert(id,owner.id(),10000,"测试资料","[]");
        jdbc.update("UPDATE fragment_knowledge SET enriched_summary='测试资料',bullet_points=JSON_ARRAY('测试'),categories=JSON_ARRAY('LEARNING'),enrichment_model='fixture',enriched_at=UTC_TIMESTAMP(3) WHERE fragment_id=?",id);
        jdbc.update("INSERT INTO fragment_video_metadata(fragment_id,user_id,title,video_url,author_name,parsed_at) VALUES(?,?,'测试资料','https://example.invalid/video','作者',UTC_TIMESTAMP(3))",id,owner.id());
        var lease=indexes.claim().orElseThrow(); assertThat(lease.fragmentId()).isEqualTo(id);
        assertThat(indexes.complete(lease,List.of(new IndexedChunk(new TextChunk("TRANSCRIPT",0,1000L,2000L,text),VectorCodec.encode(UNIT))))).isTrue();
        return id;
    }
    private JsonNode search(Owner owner,String mode,Map<String,?> body) {
        var h=new HttpHeaders();h.setBearerAuth(owner.token());h.setContentType(MediaType.APPLICATION_JSON);
        var response=http.postForEntity("/api/v1/search/unified?mode="+mode,new HttpEntity<>(body,h),JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        return response.getBody();
    }
    private List<Long> ids(JsonNode response) {
        var ids=new ArrayList<Long>();response.path("items").forEach(item->ids.add(item.path("fragmentId").asLong()));return ids;
    }
    @Test void actualCpuToolUsesOwnedMysqlSourcesAndFencesDeletionInFreshTransaction() throws Exception {
        var owner=login();var other=login();
        long distractor=video(owner,"Java 继承使用 extends 关键字。","b23.tv");
        long correct=video(owner,ANSWER,"b23.tv");
        long foreign=video(other,"foreign-private-marker "+ANSWER,"b23.tv");
        var tool=tools.bind(new CurrentUser(owner.id()));
        var output=new com.fasterxml.jackson.databind.ObjectMapper().readTree(tool.execute(ToolExecutionRequest.builder()
                .name(HistorySearchTool.SEGMENTS_NAME).arguments("{\"query\":\""+QUERY+"\"}").build()));
        assertThat(output.path("ranking").path("state").asText()).isEqualTo("APPLIED");
        assertThat(output.path("ranking").path("model").asText()).isEqualTo(RerankClient.MODEL);
        assertThat(output.path("items").get(0).path("fragmentId").asLong()).isEqualTo(correct);
        assertThat(tool.cards()).extracting(SearchResponse.Hit::fragmentId).containsExactly(correct,distractor).doesNotContain(foreign);
        assertThat(tool.cards().getFirst().match().text()).isEqualTo(ANSWER);
        assertThat(tool.cards().getFirst().match().startMs()).isEqualTo(1000L);
        tool.ensureKnowledgeCurrent();
        var reading=reader.read(owner.id(),new SearchRequest(QUERY,null,null,null,null,null,5));
        assertThat(reader.current(other.id(),reading.proof())).isFalse();
        jdbc.update("DELETE FROM fragments WHERE id=? AND user_id=?",correct,owner.id());
        assertThat(reader.current(owner.id(),reading.proof())).isFalse();
        assertThatThrownBy(tool::ensureKnowledgeCurrent).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_SOURCE_CHANGED"));
    }
    @Test void controlledModelCompletesWithRealCpuToolCitationsAndRejectsChangedEvidence() {
        var owner=login();long id=video(owner,ANSWER,"b23.tv");
        for(boolean change:List.of(false,true)) {
            var model=mock(StreamingChatModel.class);
            @SuppressWarnings("unchecked") ObjectProvider<StreamingChatModel> provider=mock(ObjectProvider.class);
            when(provider.getIfAvailable()).thenReturn(model);
            var engine=new ChatTurnEngine(provider,tools,new ChatTurnProperties(Duration.ofSeconds(30),1));
            var rounds=new AtomicInteger();
            doAnswer(inv->{
                ChatRequest request=inv.getArgument(0);StreamingChatResponseHandler callback=inv.getArgument(1);
                if(rounds.getAndIncrement()==0)callback.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from(ToolExecutionRequest.builder().id("owned")
                        .name(HistorySearchTool.SEGMENTS_NAME).arguments("{\"query\":\""+QUERY+"\"}").build())).build());
                else {
                    String raw=((ToolExecutionResultMessage)request.messages().getLast()).text();
                    var out=new com.fasterxml.jackson.databind.ObjectMapper().readTree(raw);
                    assertThat(out.path("ranking").path("state").asText()).isEqualTo("APPLIED");
                    String citation=out.path("items").get(0).path("citation").asText();
                    if(change)jdbc.update("DELETE FROM fragment_index_chunks WHERE fragment_id=?",id);
                    callback.onCompleteResponse(ChatResponse.builder().aiMessage(AiMessage.from(ANSWER+citation)).build());
                }return null;
            }).when(model).chat(any(ChatRequest.class),any(StreamingChatResponseHandler.class));
            if(change)assertThatThrownBy(()->engine.stream(new CurrentUser(owner.id()),List.of(),QUERY,new TurnCancellation(),new ChatTurnListener(){}))
                    .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_SOURCE_CHANGED"));
            else {var result=engine.stream(new CurrentUser(owner.id()),List.of(),QUERY,new TurnCancellation(),new ChatTurnListener(){});
                assertThat(result.cards()).hasSize(1);assertThat(result.cards().getFirst().fragmentId()).isEqualTo(id);
                assertThat(result.cards().getFirst().match().text()).isEqualTo(ANSWER);assertThat(result.answer()).contains("[资料"+id+"#0]");
            }
        }
    }
    @Test void actualMysqlFourChannelToolProjectionKeepsCitationsAndIndirectEvidenceSeparate() throws Exception {
        var owner=login();long id=video(owner,"关闭文件时使用 try-with-resources。","b23.tv");
        jdbc.update("INSERT INTO fragment_stored_media(fragment_id,user_id,kind,bucket,object_key,size_bytes,sha256,content_type,stored_at) VALUES(?,?,'VIDEO','fixture','fixture',3,REPEAT('a',64),'video/mp4',UTC_TIMESTAMP(3))",id,owner.id());
        jdbc.update("INSERT INTO visual_jobs(user_id,fragment_id,source_sha256,status,due_at,created_at,updated_at) VALUES(?,?,REPEAT('a',64),'READY',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",owner.id(),id);
        jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(?,?,1000,REPEAT('a',64),'fixture','fixture',REPEAT('b',64),3,'OK','关闭文件的示例代码',JSON_OBJECT())",id,owner.id());
        jdbc.update("INSERT INTO visual_embeddings(fragment_id,user_id,at_ms,status,model_version,vector_bytes) VALUES(?,?,1000,'OK','fixture-clip',?)",id,owner.id(),VectorCodec.encode(UNIT));
        jdbc.update("INSERT INTO knowledge_segments(user_id,fragment_id,start_ms,end_ms,note,created_at,updated_at) VALUES(?,?,1000,2000,'关闭文件的学习笔记',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",owner.id(),id);
        var tool=tools.bind(new CurrentUser(owner.id()));
        var out=new com.fasterxml.jackson.databind.ObjectMapper().readTree(tool.execute(ToolExecutionRequest.builder()
                .name(HistorySearchTool.SEGMENTS_NAME).arguments("{\"query\":\"关闭文件\"}").build()));
        assertThat(out.path("ranking").path("state").asText()).isEqualTo("APPLIED");
        var channels=new ArrayList<String>();var markers=new HashSet<String>();
        out.path("items").forEach(e->{channels.add(e.path("channel").asText());assertThat(markers.add(e.path("citation").asText())).isTrue();});
        assertThat(channels).containsExactly("HYBRID","NOTES","SCREEN","IMAGES");
        assertThat(out.path("items").get(1).path("segmentId").asLong()).isPositive();
        assertThat(out.path("items").get(2).path("evidenceStatus").asText()).isEqualTo("MACHINE_OCR_REQUIRES_REVIEW");
        assertThat(out.path("items").get(3).path("evidenceStatus").asText()).isEqualTo("VISUAL_CANDIDATE_NOT_PROOF");
        assertThat(tool.cards()).hasSize(4);tool.ensureKnowledgeCurrent();
        jdbc.update("UPDATE knowledge_segments SET note='已经修改的笔记' WHERE fragment_id=? AND user_id=?",id,owner.id());
        assertThatThrownBy(tool::ensureKnowledgeCurrent).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_SOURCE_CHANGED"));
    }
}

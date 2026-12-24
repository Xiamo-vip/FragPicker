package com.fragpicker.knowledge.search;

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
class RerankIntegrationTest {
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired IndexStore indexes;
    @MockitoBean LocalEmbeddingService embeddings;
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
    }
    @BeforeEach void vectors() {
        when(embeddings.embedQuery(anyString())).thenReturn(Embedding.from(UNIT));
        when(embeddings.embedDocument(anyString())).thenReturn(Embedding.from(UNIT));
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
        var response=http.postForEntity("/api/v1/search/segments?mode="+mode,new HttpEntity<>(body,h),JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        return response.getBody();
    }
    private List<Long> ids(JsonNode response) {
        var ids=new ArrayList<Long>();response.path("items").forEach(item->ids.add(item.path("fragmentId").asLong()));return ids;
    }
    @Test void actualCpuReranksOwnedMysqlEvidenceAndPreservesOldModeAndCitations() {
        var owner=login();var other=login();
        long distractor=video(owner,"Java 继承使用 extends 关键字。","b23.tv");
        long correct=video(owner,ANSWER,"b23.tv");
        long third=video(owner,"文件可以用 UTF-8 编码保存。","b23.tv");
        long foreign=video(other,"foreign-private-marker "+ANSWER,"b23.tv");
        var request=Map.of("query",QUERY,"limit",10,"userId",other.id());
        var baseline=search(owner,"HYBRID",request);
        assertThat(baseline.path("ranking").path("state").asText()).isEqualTo("NOT_REQUESTED");
        assertThat(ids(baseline)).containsExactlyInAnyOrder(distractor,correct,third);
        var ranked=search(owner,"HYBRID_RERANK",request);
        assertThat(ranked.path("ranking").path("state").asText()).isEqualTo("APPLIED");
        assertThat(ranked.path("ranking").path("model").asText()).isEqualTo(RerankClient.MODEL);
        assertThat(ids(ranked)).containsExactlyInAnyOrder(distractor,correct,third).doesNotContain(foreign);
        var first=ranked.path("items").get(0);assertThat(first.path("fragmentId").asLong()).isEqualTo(correct);
        assertThat(first.path("match").path("text").asText()).isEqualTo(ANSWER);
        assertThat(first.path("match").path("startMs").asLong()).isEqualTo(1000);
        assertThat(first.path("match").path("endMs").asLong()).isEqualTo(2000);
        assertThat(first.path("semanticScore").asDouble()).isEqualTo(1);
        assertThat(search(owner,"HYBRID",request)).isEqualTo(baseline);
    }
    @Test void platformTopicAndDeletionApplyBeforeRerankIncludingWarmSearch() {
        var owner=login();var other=login();long allowed=video(owner,ANSWER,"b23.tv");
        video(owner,ANSWER,"v.douyin.com");video(other,ANSWER,"b23.tv");
        String key=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO learning_topics(user_id,request_key,request_hash,name,description,created_at,updated_at) VALUES(?,?,REPEAT('a',64),'专题','',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",owner.id(),key);
        long topic=jdbc.queryForObject("SELECT id FROM learning_topics WHERE user_id=? AND request_key=?",Long.class,owner.id(),key);
        jdbc.update("INSERT INTO learning_topic_fragments(topic_id,user_id,fragment_id,joined_at) VALUES(?,?,?,UTC_TIMESTAMP(3))",topic,owner.id(),allowed);
        var request=Map.of("query",QUERY,"platform","BILIBILI","topicId",topic);
        var result=search(owner,"HYBRID_RERANK",request);assertThat(ids(result)).containsExactly(allowed);
        assertThat(result.path("ranking").path("candidates").asInt()).isEqualTo(1);
        assertThat(ids(search(other,"HYBRID_RERANK",request))).isEmpty();
        jdbc.update("DELETE FROM learning_topic_fragments WHERE user_id=? AND topic_id=?",owner.id(),topic);
        assertThat(ids(search(owner,"HYBRID_RERANK",request))).isEmpty();
        jdbc.update("DELETE FROM fragments WHERE user_id=? AND id=?",owner.id(),allowed);
        assertThat(ids(search(owner,"HYBRID_RERANK",Map.of("query",QUERY,"platform","BILIBILI")))).isEmpty();
    }
    @Test void emptyKnowledgeBaseDoesNotClaimInferenceAndAnonymousCallsStayUnauthorized() {
        var owner=login();var result=search(owner,"HYBRID_RERANK",Map.of("query",QUERY));
        assertThat(ids(result)).isEmpty();assertThat(result.path("ranking").path("state").asText()).isEqualTo("EMPTY");
        assertThat(http.postForEntity("/api/v1/search/segments?mode=HYBRID_RERANK",Map.of("query",QUERY),JsonNode.class)
                .getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}

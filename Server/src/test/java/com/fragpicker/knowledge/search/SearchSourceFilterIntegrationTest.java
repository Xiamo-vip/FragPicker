package com.fragpicker.knowledge.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fragpicker.ingestion.*;
import com.fragpicker.integration.visual.VisualClient;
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

/** Real HTTP/MySQL; fixed unit vectors test filtering, not semantic quality or cloud interoperability. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("database")
@EnabledIfEnvironmentVariable(named="DB_TEST_URL",matches=".+")
class SearchSourceFilterIntegrationTest {
    private static final String MODEL="fixture:source-scope:v1";
    private static final float[] UNIT=new float[512];
    static { UNIT[0]=1; }
    @Autowired TestRestTemplate http;
    @Autowired JdbcTemplate jdbc;
    @Autowired SubmissionService submissions;
    @Autowired KnowledgeResultMapper knowledge;
    @Autowired IndexStore indexes;
    @MockitoBean LocalEmbeddingService embeddings;
    @MockitoBean VisualClient visual;
    private final List<Long> owners=new ArrayList<>();
    private static final List<String> PATHS=List.of("/api/v1/fragments/search",
        "/api/v1/search/segments?mode=BASELINE&perVideo=3","/api/v1/search/segments?mode=HYBRID&perVideo=3",
        "/api/v1/search/notes","/api/v1/search/visual","/api/v1/search/images","/api/v1/search/unified");
    @DynamicPropertySource static void database(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url",()->System.getenv("DB_TEST_URL"));
        r.add("spring.datasource.username",()->System.getenv("DB_TEST_USERNAME"));
        r.add("spring.datasource.password",()->System.getenv("DB_TEST_PASSWORD"));
        r.add("fragpicker.integrations.visual.enabled",()->true);
        r.add("fragpicker.integrations.visual.semantic",()->true);
        r.add("fragpicker.integrations.visual.endpoint",()->"http://127.0.0.1:1");
        r.add("fragpicker.integrations.visual.token",()->"test-local-only");
    }
    @BeforeEach void vectors() {
        when(embeddings.embedQuery(anyString())).thenReturn(Embedding.from(UNIT));
        when(embeddings.embedDocument(anyString())).thenReturn(Embedding.from(UNIT));
        when(visual.embedText(anyString())).thenReturn(new VisualClient.Embedding(VisualClient.Status.OK,MODEL,UNIT));
    }
    @AfterEach void cleanup() { for(long owner:owners)jdbc.update("DELETE FROM users WHERE id=?",owner); }
    private record Owner(long id,String token) {}
    private Owner login() {
        var body=Map.of("username","scope_"+UUID.randomUUID().toString().replace("-","").substring(0,16),"password","Integration-password-123");
        var registered=http.postForEntity("/api/v1/auth/register",body,JsonNode.class);assertThat(registered.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        long id=registered.getBody().path("id").asLong();owners.add(id);
        var logged=http.postForEntity("/api/v1/auth/login",body,JsonNode.class);assertThat(logged.getStatusCode()).isEqualTo(HttpStatus.OK);
        return new Owner(id,logged.getBody().path("accessToken").asText());
    }
    private HttpHeaders headers(Owner owner) { var h=new HttpHeaders();h.setBearerAuth(owner.token());h.setContentType(MediaType.APPLICATION_JSON);return h; }
    private ResponseEntity<JsonNode> post(Owner owner,String path,Object body) { return http.postForEntity(path,new HttpEntity<>(body,headers(owner)),JsonNode.class); }
    private long video(Owner owner,String host) {
        var item=submissions.submit(owner.id(),UUID.randomUUID().toString(),new SubmissionRequest("https://b23.tv/"+UUID.randomUUID()+"/",null));
        long id=item.fragmentId();
        jdbc.update("UPDATE fragments SET source_host=?,status='INDEX_PENDING',business_date='2026-10-06' WHERE id=?",host,id);
        jdbc.update("UPDATE ingestion_jobs SET stage='INDEX_PENDING' WHERE id=?",item.jobId());
        knowledge.insert(id,owner.id(),10000,"检索资料","[]");
        jdbc.update("UPDATE fragment_knowledge SET enriched_summary='检索资料',bullet_points=JSON_ARRAY('检索'),categories=JSON_ARRAY('LEARNING'),enrichment_model='fixture',enriched_at=UTC_TIMESTAMP(3) WHERE fragment_id=?",id);
        jdbc.update("INSERT INTO fragment_video_metadata(fragment_id,user_id,title,video_url,author_name,parsed_at) VALUES(?,?,'检索资料','https://example.invalid/video','共同作者',UTC_TIMESTAMP(3))",id,owner.id());
        var lease=indexes.claim().orElseThrow();assertThat(lease.fragmentId()).isEqualTo(id);
        assertThat(indexes.complete(lease,List.of(new IndexedChunk(new TextChunk("TRANSCRIPT",0,1000L,2000L,"检索资料"),VectorCodec.encode(UNIT))))).isTrue();
        jdbc.update("INSERT INTO fragment_stored_media(fragment_id,user_id,kind,bucket,object_key,size_bytes,sha256,content_type,stored_at) VALUES(?,?,'VIDEO','fixture','fixture',3,REPEAT('a',64),'video/mp4',UTC_TIMESTAMP(3))",id,owner.id());
        jdbc.update("INSERT INTO visual_jobs(user_id,fragment_id,source_sha256,status,due_at,created_at,updated_at) VALUES(?,?,REPEAT('a',64),'READY',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",owner.id(),id);
        jdbc.update("INSERT INTO fragment_visual_frames(fragment_id,user_id,at_ms,dhash,bucket,object_key,sha256,size_bytes,ocr_status,ocr_text,ocr_evidence) VALUES(?,?,1000,REPEAT('a',64),'fixture','fixture',REPEAT('b',64),3,'OK','检索资料',JSON_OBJECT())",id,owner.id());
        jdbc.update("INSERT INTO visual_embeddings(fragment_id,user_id,at_ms,status,model_version,vector_bytes) VALUES(?,?,1000,'OK',?,?)",id,owner.id(),MODEL,VectorCodec.encode(UNIT));
        jdbc.update("INSERT INTO knowledge_segments(user_id,fragment_id,start_ms,end_ms,note,created_at,updated_at) VALUES(?,?,1000,2000,'检索笔记',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",owner.id(),id);
        return id;
    }
    private long topic(Owner owner,String name) {
        String key=UUID.randomUUID().toString();
        jdbc.update("INSERT INTO learning_topics(user_id,request_key,request_hash,name,description,created_at,updated_at) VALUES(?,?,REPEAT('a',64),?,'',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))",owner.id(),key,name);
        return jdbc.queryForObject("SELECT id FROM learning_topics WHERE user_id=? AND request_key=?",Long.class,owner.id(),key);
    }
    private void join(Owner owner,long topic,long video) { jdbc.update("INSERT INTO learning_topic_fragments(topic_id,user_id,fragment_id,joined_at) VALUES(?,?,?,UTC_TIMESTAMP(3))",topic,owner.id(),video); }
    private void expect(Owner owner,Map<String,?> body,Long... ids) {
        for(String path:PATHS) {
            var result=post(owner,path,body);assertThat(result.getStatusCode()).as(path).isEqualTo(HttpStatus.OK);
            assertThat(result.getHeaders().getCacheControl()).isEqualTo("no-store");
            var actual=new ArrayList<Long>();for(var hit:result.getBody().path("items"))actual.add(hit.path("fragmentId").asLong());
            assertThat(actual).as(path).containsExactlyInAnyOrder(ids);
        }
    }
    @Test void allChannelsApplyPlatformAndOwnedTopicBeforeLimitWithoutDuplicatingMemberships() {
        var owner=login();var foreign=login();long a=topic(owner,"专题甲"),b=topic(owner,"专题乙"),other=topic(foreign,"其他专题");
        long kept=video(owner,"b23.tv");join(owner,a,kept);join(owner,b,kept);
        long wrongPlatform=video(owner,"v.douyin.com");join(owner,a,wrongPlatform);
        long wrongTopic=video(owner,"www.bilibili.com");join(owner,b,wrongTopic);
        long suffix=video(owner,"www.bilibili.com.evil.test");join(owner,a,suffix);
        long hidden=video(foreign,"b23.tv");join(foreign,other,hidden);
        expect(owner,Map.of("query","检索","platform"," bilibili ","topicId",a,"limit",1),kept);
        expect(owner,Map.of("query","检索","platform","DOUYIN","topicId",a),wrongPlatform);
        expect(owner,Map.of("query","检索","platform","OTHER","topicId",a),suffix);
        expect(owner,Map.of("query","检索","platform","BILIBILI"),kept,wrongTopic);
        expect(owner,Map.of("query","检索","platform","BILIBILI","topicId",a,"author","共同","keyword","检索","category","LEARNING","fromDate","2026-10-06","toDate","2026-10-06"),kept);
        expect(owner,Map.of("query","检索","topicId",other,"userId",foreign.id()));
        expect(foreign,Map.of("query","检索","topicId",a,"userId",owner.id()));
    }
    @Test void membershipRemovalTopicDeletionAndVideoDeletionInvalidateWarmHybridResults() {
        var owner=login();long a=topic(owner,"专题甲"),b=topic(owner,"专题乙");long first=video(owner,"b23.tv"),second=video(owner,"m.bilibili.com");
        join(owner,a,first);join(owner,b,second);
        var request=new HashMap<String,Object>(Map.of("query","检索","platform","BILIBILI","topicId",a));
        expect(owner,request,first);request.put("topicId",b);expect(owner,request,second);
        jdbc.update("DELETE FROM learning_topic_fragments WHERE user_id=? AND topic_id=? AND fragment_id=?",owner.id(),b,second);
        expect(owner,request);join(owner,b,second);expect(owner,request,second);
        jdbc.update("UPDATE learning_topics SET name='',description='',deleted_at=UTC_TIMESTAMP(3),revision=revision+1 WHERE user_id=? AND id=?",owner.id(),b);
        expect(owner,request);request.put("topicId",a);expect(owner,request,first);
        jdbc.update("DELETE FROM fragments WHERE user_id=? AND id=?",owner.id(),first);expect(owner,request);
    }
    @Test void emptyOrForeignTopicAndMismatchedPlatformNeverLeakAcrossUnfilteredWarmSearches() {
        var owner=login();long a=topic(owner,"空专题");long id=video(owner,"www.iesdouyin.com");
        expect(owner,Map.of("query","检索"),id);
        expect(owner,Map.of("query","检索","topicId",a));
        expect(owner,Map.of("query","检索","topicId",Long.MAX_VALUE));
        expect(owner,Map.of("query","检索","platform","BILIBILI"));
        expect(owner,Map.of("query","检索","platform","DOUYIN"),id);
        expect(owner,Map.of("query","检索"),id);
    }
    @Test void rejectsInvalidNewParametersBeforeModelCallsAndRequiresLoginForCatalog() {
        var owner=login();
        for(String path:PATHS) {
            for(Object value:List.of(0,-1,1.5,1.0,"1",true))
                assertThat(post(owner,path,Map.of("query","检索","topicId",value)).getStatusCode()).as(path).isEqualTo(HttpStatus.BAD_REQUEST);
            assertThat(post(owner,path,Map.of("query","检索","platform","UNKNOWN")).getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        }
        verifyNoInteractions(embeddings,visual);
        assertThat(http.getForEntity("/api/v1/search/platforms",JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        var catalog=http.exchange("/api/v1/search/platforms",HttpMethod.GET,new HttpEntity<>(headers(owner)),JsonNode.class);
        assertThat(catalog.getStatusCode()).isEqualTo(HttpStatus.OK);assertThat(catalog.getBody()).hasSize(SearchPlatform.values().length);
    }
}

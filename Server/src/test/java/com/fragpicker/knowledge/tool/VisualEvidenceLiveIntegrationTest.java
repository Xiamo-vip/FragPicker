package com.fragpicker.knowledge.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.chat.turn.EvidenceReview;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.mybatis.spring.SqlSessionFactoryBean;
import org.mybatis.spring.SqlSessionTemplate;
import com.fragpicker.integration.visual.*;
import com.fragpicker.knowledge.search.*;
import java.net.URI;
import java.time.Duration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import static org.assertj.core.api.Assertions.*;

/** Opt-in READ ONLY smoke over an existing isolated corpus. No fixtures, ingestion or paid inference. */
@EnabledIfEnvironmentVariable(named="FRAGPICKER_VISUAL_TOOL_LIVE",matches="true")
class VisualEvidenceLiveIntegrationTest {
    HistoryToolFactory factory;JdbcTemplate jdbc;ObjectMapper json;VisualClient client;
    @BeforeEach void local()throws Exception {
        String url=System.getenv("DB_TEST_URL"),endpoint=System.getenv("VISUAL_CLIENT_ENDPOINT");
        if(url==null || !url.startsWith("jdbc:mysql://127.0.0.1:") || url.contains("sessionVariables") || endpoint==null || !endpoint.matches("http://127[.]0[.]0[.]1:[0-9]+"))throw new IllegalStateException("Explicit isolated loopback services required");
        var ds=new DriverManagerDataSource(url,System.getenv("DB_TEST_USERNAME"),System.getenv("DB_TEST_PASSWORD"));
        var props=new Properties();props.setProperty("sessionVariables","transaction_read_only=1");ds.setConnectionProperties(props);
        jdbc=new JdbcTemplate(ds);assertThat(jdbc.queryForObject("SELECT @@session.transaction_read_only",Integer.class)).isOne();
        var configuration=new org.apache.ibatis.session.Configuration();configuration.setMapUnderscoreToCamelCase(true);
        configuration.addMapper(SearchMapper.class);configuration.addMapper(ImageSearchMapper.class);
        var bean=new SqlSessionFactoryBean();bean.setDataSource(ds);bean.setConfiguration(configuration);
        var session=new SqlSessionTemplate(Objects.requireNonNull(bean.getObject()));json=new ObjectMapper().findAndRegisterModules();
        var limits=new SearchProperties(10000,Duration.ofSeconds(60),.3,.05);
        var visual=new VisualProperties(true,URI.create(endpoint),System.getenv("MEDIA_WORKER_TOKEN"),60,true,Duration.ofSeconds(30),true,0);
        client=new VisualClient(visual);var provider=new StaticListableBeanFactory(Map.of("visual",client)).getBeanProvider(VisualClient.class);
        factory=new HistoryToolFactory(new SearchService(session.getMapper(SearchMapper.class),null,limits,json),json,null,null,null,null,null,null,
            new ImageSearchService(session.getMapper(ImageSearchMapper.class),provider,visual,limits,.30));
    }
    @AfterEach void close()throws Exception{if(client!=null)client.close();}
    String counts(){return jdbc.queryForList("SELECT id,user_id,status,updated_at FROM fragments ORDER BY id").toString()+jdbc.queryForList("SELECT id,state,revision FROM visual_embedding_backfills ORDER BY id").toString()+jdbc.queryForList("SELECT fragment_id,at_ms,SHA2(vector_bytes,256) AS digest FROM visual_embeddings ORDER BY fragment_id,at_ms").toString();}
    @Test void readsActualOcrAndCpuVectorsWithNoNewJobsAndNoForeignSources()throws Exception {
        long owner=Long.parseLong(System.getenv("VISUAL_TOOL_OWNER")),video=Long.parseLong(System.getenv("VISUAL_TOOL_VIDEO"));
        assertThat(owner).isGreaterThan(1000000000L);
        assertThat(jdbc.queryForObject("SELECT instance_id FROM server_instance WHERE id=1",String.class)).isEqualTo(System.getenv("VISUAL_TOOL_INSTANCE"));
        assertThat(jdbc.queryForObject("SELECT user_id FROM fragments WHERE id=?",Long.class,video)).isEqualTo(owner);
        String before=counts();
        String ocr=jdbc.queryForObject("SELECT ocr_text FROM fragment_visual_frames WHERE user_id=? AND fragment_id=? AND ocr_status='OK' AND CHAR_LENGTH(ocr_text)>4 ORDER BY at_ms LIMIT 1",String.class,owner,video);
        String q=ocr.lines().map(String::strip).filter(s->s.length()>3 && s.codePoints().noneMatch(Character::isISOControl)).findFirst().orElseThrow();q=q.substring(0,Math.min(16,q.length()));
        var t=factory.bind(new CurrentUser(owner));var o=json.readTree(t.searchVisualEvidence("OCR",q,null,null,null,null,null));
        assertThat(o.path("status").asText()).isEqualTo("OK");assertThat(o.path("items").size()).isGreaterThan(0);
        for(var h:t.cards()){assertThat(h.fragmentId()).isEqualTo(video);assertThat(h.match().sourceKind()).isEqualTo("OCR");assertThat(h.match().text()).contains(q);assertThat(h.match().endMs()).isNull();}
        var images=factory.bind(new CurrentUser(owner));var out=json.readTree(images.execute(ToolExecutionRequest.builder().name(HistorySearchTool.VISUAL_NAME).arguments(json.writeValueAsString(Map.of("mode","IMAGE","query","一名戴白色发带的长发女性和一名黑色上衣男性，上下分屏"))).build()));
        assertThat(out.path("status").asText()).isEqualTo("OK");assertThat(out.path("evidenceStatus").asText()).isEqualTo("VISUAL_CANDIDATE_NOT_PROOF");assertThat(images.cards()).isNotEmpty();
        for(var h:images.cards()) {
            assertThat(h.fragmentId()).isEqualTo(video);assertThat(h.match().sourceKind()).isEqualTo("IMAGE_SIMILARITY");
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM fragment_visual_frames WHERE user_id=? AND fragment_id=? AND at_ms=?",Integer.class,owner,video,h.match().startMs())).isOne();
            var review=EvidenceReview.inspect(h.match().text()+"[资料"+h.fragmentId()+"#"+h.match().chunkOrdinal()+"]",List.of(h));assertThat(review.checks().getFirst().status()).isEqualTo(EvidenceReview.Status.INSUFFICIENT);
        }
        var foreign=factory.bind(new CurrentUser(Long.MAX_VALUE));assertThat(json.readTree(foreign.searchVisualEvidence("OCR",q,null,null,null,null,null)).path("items").isEmpty()).isTrue();assertThat(json.readTree(foreign.searchVisualEvidence("IMAGE","白色发带",null,null,null,null,null)).path("items").isEmpty()).isTrue();assertThat(foreign.cards()).isEmpty();
        assertThat(counts()).isEqualTo(before);
        System.out.println("REAL_VISUAL_TOOL_OK OCR="+t.cards().size()+" IMAGE="+images.cards().size()+" FOREIGN=0 UNCHANGED=true");
    }
}

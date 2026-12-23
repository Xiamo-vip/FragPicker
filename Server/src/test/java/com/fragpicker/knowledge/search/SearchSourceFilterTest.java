package com.fragpicker.knowledge.search;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import java.time.Duration;
import java.util.*;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SearchSourceFilterTest {
    private SearchRequest request(String platform, Long topic) {
        return new SearchRequest("检索", null, null, null, null, null, 5, null, null, platform, topic);
    }
    @Test void legacyConstructorsKeepTheirUnfilteredScope() {
        assertThat(new SearchRequest("检索",null,null,null,null,null,5).platform()).isNull();
        assertThat(new SearchRequest("检索",null,null,null,null,null,5,"EXAM",null).topicId()).isNull();
        assertThat(new SearchScope(7,"检索",null,null,null,null,null,5).platform()).isNull();
        assertThat(new SearchScope(7,"检索",null,null,null,null,null,5,"EXAM",null).topicId()).isNull();
    }
    @Test void normalizesPlatformAndPreservesBigintTopicAndAuthenticatedOwner() {
        var scope = SearchService.validate(7, request(" bilibili ", 4_294_967_299L));
        assertThat(scope.userId()).isEqualTo(7); assertThat(scope.platform()).isEqualTo("BILIBILI");
        assertThat(scope.topicId()).isEqualTo(4_294_967_299L);
        assertThat(scope.platformHosts()).containsExactly("www.bilibili.com","m.bilibili.com","b23.tv");
        assertThat(scope.toString()).doesNotContain("检索","BILIBILI","4294967299");
        assertThat(request("DOUYIN", 123L).toString()).doesNotContain("检索","DOUYIN","123");
    }
    @Test void invalidFiltersNeverReachDatabaseOrEmbedding() {
        var data=mock(SearchMapper.class);var model=mock(LocalEmbeddingService.class);
        var service=new SearchService(data,model,new SearchProperties(100,Duration.ofSeconds(10),.4,.1),new ObjectMapper());
        for(String platform:List.of("", " ", "UNKNOWN", "%", "DOUYIN\n", "x".repeat(33)))
            assertThatThrownBy(() -> service.search(7,request(platform,null))).isInstanceOf(ApiException.class);
        for(long topic:new long[]{0,-1,Long.MIN_VALUE})
            assertThatThrownBy(() -> service.search(7,request(null,topic))).isInstanceOf(ApiException.class);
        verifyNoInteractions(data,model);
    }
    @Test void topicJsonRejectsFractionsExponentsStringsBooleansAndOverflowInsteadOfCoercing() throws Exception {
        var json=new ObjectMapper();
        for(String id:List.of("1.5","1.0","1e0","\"1\"","true","9223372036854775808"))
            assertThatThrownBy(() -> json.readValue("{\"query\":\"检索\",\"topicId\":"+id+"}",SearchRequest.class))
                    .isInstanceOf(com.fasterxml.jackson.core.JsonProcessingException.class);
        assertThat(json.readValue("{\"query\":\"检索\",\"topicId\":9223372036854775807}",SearchRequest.class).topicId()).isEqualTo(Long.MAX_VALUE);
        assertThat(json.readValue("{\"query\":\"检索\",\"topicId\":null}",SearchRequest.class).topicId()).isNull();
        assertThat(json.readValue("{\"query\":\"检索\"}",SearchRequest.class).topicId()).isNull();
    }
    @Test void everyCandidateAndRevalidationQueryBindsBothFiltersBeforeReturningRows() {
        var configuration=new Configuration();configuration.addMapper(SearchMapper.class);configuration.addMapper(ImageSearchMapper.class);
        var params=new HashMap<String,Object>();params.put("scope",SearchService.validate(7,request("BILIBILI",123L)));
        params.put("model","fixture");params.put("chunker","fixture");params.put("perVideo",3);params.put("size",128);
        params.put("id",1L);params.put("at",0L);params.put("afterFragment",0L);params.put("afterOrdinal",-1);
        params.put("keys",List.of(new HybridIndex.Key(1,0)));
        for(String method:List.of("countChunks","page","card","stamps","evidence","notes","visual"))
            checkSql(configuration.getMappedStatement(SearchMapper.class.getName()+"."+method).getBoundSql(params));
        checkSql(configuration.getMappedStatement(ImageSearchMapper.class.getName()+".page").getBoundSql(params));
        params.put("scope",SearchService.validate(7,request("OTHER",null)));
        assertThat(configuration.getMappedStatement(ImageSearchMapper.class.getName()+".page").getBoundSql(params).getSql())
                .contains("NOT IN");
    }
    private void checkSql(org.apache.ibatis.mapping.BoundSql sql) {
        assertThat(sql.getSql()).contains("f.source_host", "learning_topic_fragments", "t.deleted_at IS NULL", "tf.user_id=f.user_id")
                .doesNotContain("www.bilibili.com","b23.tv");
        assertThat(sql.getParameterMappings()).anyMatch(p -> p.getProperty().equals("scope.topicId"));
        assertThat(sql.getAdditionalParameter("__frch_host_0")).isEqualTo("www.bilibili.com");
    }
    @Test void hostGroupsAreDisjointAndDoNotMergeDifferentPlatformsOrSuffixImpostors() {
        var all=Arrays.stream(SearchPlatform.values()).flatMap(p->p.hosts().stream()).toList();
        assertThat(all).doesNotHaveDuplicates();assertThat(SearchPlatform.knownHosts()).hasSameElementsAs(all);
        assertThat(SearchPlatform.PIPIX.hosts()).containsExactly("h5.pipix.com");
        assertThat(SearchPlatform.PIPIGX.hosts()).containsExactly("h5.pipigx.com");
        assertThat(SearchPlatform.ZUIYOU.hosts()).containsExactly("share.xiaochuankeji.cn");
        assertThat(SearchPlatform.BILIBILI.hosts()).doesNotContain("www.bilibili.com.evil.test");
        assertThat(SearchPlatform.OTHER.hosts()).isEmpty();
        assertThat(SearchService.validate(7,request("OTHER",null)).platformHosts()).hasSameElementsAs(all);
    }
    @Test void catalogCoversTheCurrentConfiguredDefaultHostsWithoutExpandingIngestion() throws Exception {
        String yaml;
        try(var stream=getClass().getResourceAsStream("/application.yml")){yaml=new String(stream.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);}
        var m=java.util.regex.Pattern.compile("allowed-hosts: \\$\\{INGESTION_ALLOWED_HOSTS:([^}]+)}").matcher(yaml);
        assertThat(m.find()).isTrue();assertThat(SearchPlatform.knownHosts()).hasSameElementsAs(List.of(m.group(1).split(",")));
        var response=new SearchController(null,null).platforms(new CurrentUser(7L));
        assertThat(response.getHeaders().getCacheControl()).isEqualTo("no-store");
        assertThat(response.getBody()).hasSize(SearchPlatform.values().length).allMatch(p->!p.label().isBlank());
    }
    @Test void unifiedPoolPreservesBothFiltersForEveryChannelInsteadOfOnlyFilteringFinalHits() {
        var search=mock(SearchService.class);var images=mock(ImageSearchService.class);
        when(search.hybridSegments(eq(7L),any(),eq(10))).thenReturn(new SearchResponse(List.of(),0));
        when(search.notes(eq(7L),any(),eq(10))).thenReturn(new SearchService.NoteResult(List.of()));
        when(search.visual(eq(7L),any(),eq(10))).thenReturn(new SearchService.VisualResult(List.of()));
        when(images.search(eq(7L),any(),eq(10))).thenReturn(new ImageSearchService.Result(List.of(),0));
        new UnifiedSearchController(search,images).unified(new CurrentUser(7L),request(" bilibili ",4_294_967_299L),3);
        var argument=org.mockito.ArgumentCaptor.forClass(SearchRequest.class);
        verify(search).hybridSegments(eq(7L),argument.capture(),eq(10));verify(search).notes(eq(7L),argument.capture(),eq(10));
        verify(search).visual(eq(7L),argument.capture(),eq(10));verify(images).search(eq(7L),argument.capture(),eq(10));
        assertThat(argument.getAllValues()).allSatisfy(p->{assertThat(p.platform()).isEqualTo("BILIBILI");assertThat(p.topicId()).isEqualTo(4_294_967_299L);assertThat(p.limit()).isEqualTo(20);});
    }
}

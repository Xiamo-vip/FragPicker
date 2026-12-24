package com.fragpicker.knowledge.tool;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.claim.*;
import com.fragpicker.knowledge.search.*;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.http.HttpStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class SavedClaimToolTest {
    private static final String QUOTE="当数据量较小时，可以顺序扫描，例如十行数据。";
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    private final SavedClaimComparisonReader reader=mock(SavedClaimComparisonReader.class);
    private final SearchService search=mock(SearchService.class);
    private final HistoryToolFactory factory=new HistoryToolFactory(search,json,mock(com.fragpicker.digest.DigestReadService.class),
        mock(com.fragpicker.knowledge.similarity.SimilarKnowledgeReader.class),mock(com.fragpicker.knowledge.graph.GraphReadService.class),reader);
    private HistorySearchTool tool(){return factory.bind(new CurrentUser(9L));}
    private ToolExecutionRequest call(String args){return ToolExecutionRequest.builder().id("compare").name(HistorySearchTool.COMPARE_NAME).arguments(args).build();}
    private SearchResponse.Hit card(long video,String text){return new SearchResponse.Hit(video,"视频"+video,"作者",LocalDate.of(2026,12,22),"摘要",List.of(),null,null,0,0,false,new SearchResponse.Match(0,"TRANSCRIPT",0,100L,2000L,text));}
    private SavedClaimComparisonReader.Source side(long video,boolean indexed,String text){var content=new ClaimContent("检索","可以顺序扫描",List.of("当数据量较小时"),List.of("例如十行数据"),"TRANSCRIPT",0,QUOTE);
        return new SavedClaimComparisonReader.Source(video+10,video+20,video,"视频"+video,"作者",content,QUOTE,100,2000,"WITHIN_DURATION",indexed?card(video,text):null);}
    private SavedClaimComparisonReader.Item pair(boolean indexed){return new SavedClaimComparisonReader.Item(1,2,"INSUFFICIENT","用户核对后保留不确定性","USER_CORRECTED",true,"fixture-model","SELECTED_CLAIMS_V1",side(1,indexed,QUOTE),side(2,indexed,QUOTE));}
    @Test void registersOnlyReadArgumentsAndNoMutationOrModelIdentity(){
        var specs=tool().specifications();assertThat(specs).hasSize(10);var spec=specs.stream().filter(s->s.name().equals(HistorySearchTool.COMPARE_NAME)).findFirst().orElseThrow();
        assertThat(spec.parameters().properties().keySet()).containsExactlyInAnyOrder("fragmentId","referenceId","kind");assertThat(spec.parameters().required()).containsExactly("fragmentId");
        assertThat(specs).noneMatch(s->s.name().contains("create") || s.name().contains("delete") || s.name().contains("resume"));
    }
    @Test void rejectsInjectedOwnerFractionalCoercedOverflowDuplicateAndUnknownFields(){
        for(String args:List.of("{}","{\"fragmentId\":1.5}","{\"fragmentId\":\"1\"}","{\"fragmentId\":0}","{\"fragmentId\":9223372036854775808}",
            "{\"fragmentId\":1,\"userId\":9}","{\"fragmentId\":1,\"referenceId\":1}","{\"fragmentId\":1,\"includeHidden\":true}",
            "{\"fragmentId\":1,\"confirmed\":true}","{\"fragmentId\":1,\"kind\":2}","{\"fragmentId\":1,\"kind\":\"AUTHOR_WRONG\"}",
            "{\"fragmentId\":1,\"fragmentId\":2}","{\"fragmentId\":1} {}")){
            var t=tool();assertThat(t.execute(call(args))).contains("INVALID_TOOL_ARGUMENTS");assertThat(t.calls()).isOne();assertThat(t.cards()).isEmpty();
        }verifyNoInteractions(reader,search);
    }
    @Test void returnsBothTimedCitationsAndDistinguishesUserChoiceFromSemanticSupport()throws Exception{
        when(reader.read(9,1L,2L,ClaimComparison.Kind.INSUFFICIENT)).thenReturn(new SavedClaimComparisonReader.Result(List.of(pair(true)),3,1,1,true));
        var t=tool();var result=json.readTree(t.execute(call("{\"fragmentId\":1,\"referenceId\":2,\"kind\":\"INSUFFICIENT\"}")));
        assertThat(result.path("status").asText()).isEqualTo("OK");assertThat(result.path("notExhaustive").asBoolean()).isTrue();assertThat(result.path("hasMore").asBoolean()).isTrue();
        var item=result.path("items").get(0);assertThat(item.path("assessmentStatus").asText()).isEqualTo("USER_CORRECTED");assertThat(item.path("semanticSupport").asText()).isEqualTo("NOT_ASSESSED");
        assertThat(item.path("a").path("citation").asText()).isEqualTo("[资料1#0]");assertThat(item.path("b").path("citation").asText()).isEqualTo("[资料2#0]");
        assertThat(t.cards()).hasSize(2);assertThat(t.resolve("[资料2#0]").match().text()).isEqualTo(QUOTE);assertThat(result.toString()).doesNotContain("userId","note","videoMediaPath");
    }
    @Test void missingIndexKeepsHonestSavedRecordWithoutInventingCitation()throws Exception{
        when(reader.read(9,1,null,null)).thenReturn(new SavedClaimComparisonReader.Result(List.of(pair(false)),1,0,0,false));var t=tool();
        var result=json.readTree(t.execute(call("{\"fragmentId\":1}")));var source=result.path("items").get(0).path("a");
        assertThat(source.path("citation").isNull()).isTrue();assertThat(source.path("citationStatus").asText()).isEqualTo("INDEX_EVIDENCE_UNAVAILABLE");assertThat(source.path("quote").asText()).isEqualTo(QUOTE);assertThat(t.cards()).isEmpty();
    }
    @Test void citationAmbiguityIsAtomicAndDoesNotReplacePreviousToolSnapshot(){
        var prior=card(2,"旧上下文："+QUOTE);when(search.hybridSegments(eq(9L),any(),eq(3))).thenReturn(new SearchResponse(List.of(prior),1));
        when(reader.read(9,1,null,null)).thenReturn(new SavedClaimComparisonReader.Result(List.of(pair(true)),1,0,0,false));var t=tool();
        t.findKnowledgeSegments("扫描",null,null,null,null,null);assertThat(t.compareSavedClaims(1,null,null)).contains("CITATION_AMBIGUOUS");
        assertThat(t.cards()).containsExactly(prior);assertThat(t.resolve("[资料1#0]")).isNull();
    }
    @Test void sharesThreeCallBudgetAcrossAllToolsAndNeverQueriesAfterExhaustion(){
        when(reader.read(9,1,null,null)).thenReturn(new SavedClaimComparisonReader.Result(List.of(),0,0,0,false));var t=tool();
        for(int i=0;i<3;i++)assertThat(t.compareSavedClaims(1,null,null)).contains("\"status\":\"OK\"");
        assertThat(t.findKnowledgeSegments("扫描",null,null,null,null,null)).contains("TOOL_LIMIT_REACHED");verify(reader,times(3)).read(9,1,null,null);verifyNoInteractions(search);
    }
    @Test void ownershipBindingIsPerTurnAndProviderErrorsAreRedacted(){
        when(reader.read(9,1,null,null)).thenThrow(new ApiException(HttpStatus.NOT_FOUND,"CLAIM_SOURCE_NOT_FOUND","private-secret"));
        assertThat(tool().compareSavedClaims(1,null,null)).contains("CLAIM_SOURCE_NOT_FOUND").doesNotContain("private-secret");
        when(reader.read(10,1,null,null)).thenReturn(new SavedClaimComparisonReader.Result(List.of(),0,0,0,false));
        assertThat(factory.bind(new CurrentUser(10L)).compareSavedClaims(1,null,null)).contains("\"status\":\"OK\"");
        verify(reader).read(9,1,null,null);verify(reader).read(10,1,null,null);
    }
}

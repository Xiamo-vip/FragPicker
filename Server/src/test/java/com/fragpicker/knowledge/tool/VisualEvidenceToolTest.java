package com.fragpicker.knowledge.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.search.*;
import com.fragpicker.chat.turn.EvidenceReview;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.http.HttpStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class VisualEvidenceToolTest {
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    final SearchService search=mock(SearchService.class);
    final ImageSearchService images=mock(ImageSearchService.class);
    HistorySearchTool tool(){return new HistoryToolFactory(search,json,null,null,null,null,null,null,images).bind(new CurrentUser(9L));}
    ToolExecutionRequest call(String args){return ToolExecutionRequest.builder().name(HistorySearchTool.VISUAL_NAME).arguments(args).build();}
    SearchResponse.Match match(String kind,int at){return new SearchResponse.Match(at,kind,null,(long)at,null,"画面中的原始文字");}
    SearchService.VisualCard ocr(int at){return new SearchService.VisualCard(42,"标题","作者",LocalDate.of(2026,12,12),"/owned/video",null,match("OCR",at));}
    ImageSearchService.Card image(int at){return new ImageSearchService.Card(42,"标题","作者",LocalDate.of(2026,12,12),"/owned/video",null,.6,match("IMAGE_SIMILARITY",at));}
    @Test void schemaRequiresOnlyModeAndQueryAndHasNoOwnerOrWriteArguments(){
        var spec=tool().specifications().stream().filter(s->s.name().equals(HistorySearchTool.VISUAL_NAME)).findFirst().orElseThrow();
        assertThat(spec.parameters().properties().keySet()).containsExactlyInAnyOrder("mode","query","fromDate","toDate","category","author","keyword");
        assertThat(spec.parameters().required()).containsExactlyInAnyOrder("mode","query");
        assertThat(spec.description()).contains("只读","不证明","不会分析新视频","单帧");
    }
    @Test void rejectsCoercionOwnerInjectionDuplicateTrailingUnknownModeAndInvalidQueryWithoutServiceCalls(){
        for(var args:List.of("{}","[]","{\"mode\":\"OCR\",\"query\":123}","{\"mode\":\"OCR\",\"query\":\"文字\",\"userId\":1}",
                "{\"mode\":\"OCR\",\"query\":\"文字\",\"query\":\"另一句\"}","{\"mode\":\"OCR\",\"query\":\"文字\"} {}",
                "{\"mode\":\"ocr\",\"query\":\"文字\"}","{\"mode\":\"OCR\",\"query\":\" \"}")) {
            var t=tool();assertThat(t.execute(call(args))).contains("INVALID_TOOL_ARGUMENTS");assertThat(t.calls()).isOne();assertThat(t.cards()).isEmpty();
        }
        for(String q:Arrays.asList(null,"x".repeat(257),"bad\u0000text","\uD800"))assertThat(tool().searchVisualEvidence("IMAGE",q,null,null,null,null,null)).contains("INVALID_TOOL_ARGUMENTS");
        verifyNoInteractions(search,images);
    }
    @Test void ocrBindsOwnerPreservesSingleFrameAndDoesNotExposeMediaPaths()throws Exception{
        when(search.visual(eq(9L),any(),eq(3))).thenReturn(new SearchService.VisualResult(List.of(ocr(1200))));
        var t=tool();var out=json.readTree(t.execute(call("{\"mode\":\"OCR\",\"query\":\" 原始文字 \"}")));
        assertThat(out.path("evidenceStatus").asText()).isEqualTo("MACHINE_OCR_REQUIRES_REVIEW");
        var item=out.path("items").get(0);assertThat(item.path("citation").asText()).isEqualTo("[资料42#1200]");
        assertThat(item.path("endMs").isNull()).isTrue();assertThat(item.path("sourceKind").asText()).isEqualTo("OCR");
        assertThat(out.toString()).doesNotContain("/owned/","userId","similarity");
        assertThat(t.resolve("[资料42#1200]").match()).isEqualTo(ocr(1200).match());assertThat(t.cards()).hasSize(1);
        verify(search).visual(9,new SearchRequest("原始文字",null,null,null,null,null,5),3);verifyNoInteractions(images);
    }
    @Test void imageRemainsIndirectEvenWhenAnswerExactlyCopiesLabel()throws Exception{
        when(images.search(eq(9L),any(),eq(3))).thenReturn(new ImageSearchService.Result(List.of(image(61600)),12));
        var t=tool();var out=json.readTree(t.execute(call("{\"mode\":\"IMAGE\",\"query\":\"白色发带女性\"}")));
        assertThat(out.path("evidenceStatus").asText()).isEqualTo("VISUAL_CANDIDATE_NOT_PROOF");assertThat(out.path("notExhaustive").asBoolean()).isTrue();
        assertThat(t.cards().getFirst().match().sourceKind()).isEqualTo("IMAGE_SIMILARITY");
        var review=EvidenceReview.inspect("画面中的原始文字[资料42#61600]",t.cards());
        assertThat(review.checks().getFirst().status()).isEqualTo(EvidenceReview.Status.INSUFFICIENT);assertThat(review.checks().getFirst().reason()).isEqualTo("INDIRECT_SOURCE");
        verifyNoInteractions(search);
    }
    @Test void rejectsCollidingSourceKeysAtomicallyWithoutReplacingPriorEvidence(){
        when(search.visual(eq(9L),any(),eq(3))).thenReturn(new SearchService.VisualResult(List.of(ocr(1200))));
        when(images.search(eq(9L),any(),eq(3))).thenReturn(new ImageSearchService.Result(List.of(image(1300),image(1200)),2));
        var t=tool();t.searchVisualEvidence("OCR","文字",null,null,null,null,null);
        assertThat(t.searchVisualEvidence("IMAGE","画面",null,null,null,null,null)).contains("CITATION_AMBIGUOUS");
        assertThat(t.cards()).hasSize(1);assertThat(t.resolve("[资料42#1300]")).isNull();assertThat(t.resolve("[资料42#1200]").match().sourceKind()).isEqualTo("OCR");
    }
    @Test void capsResultsAndPreviewsWithoutLeakingSupplierErrors(){
        var many=new ArrayList<SearchService.VisualCard>();for(int i=0;i<8;i++)many.add(ocr(i));
        when(search.visual(eq(9L),any(),eq(3))).thenReturn(new SearchService.VisualResult(many));
        var t=tool();assertThat(t.searchVisualEvidence("OCR","文字",null,null,null,null,null)).contains("\"status\":\"OK\"");assertThat(t.cards()).hasSize(5);
        when(images.search(anyLong(),any(),eq(3))).thenThrow(new IllegalStateException("provider-secret"));
        assertThat(tool().searchVisualEvidence("IMAGE","画面",null,null,null,null,null)).contains("TOOL_UNAVAILABLE").doesNotContain("provider-secret");
        when(images.search(anyLong(),any(),eq(3))).thenThrow(new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"IMAGE_SEARCH_DISABLED","secret"));
        assertThat(tool().searchVisualEvidence("IMAGE","画面",null,null,null,null,null)).contains("IMAGE_SEARCH_DISABLED").doesNotContain("secret");
    }
    @Test void allModesShareThreeAttemptBudgetAndNeverFallbackToTranscript(){
        when(search.visual(eq(9L),any(),eq(3))).thenReturn(new SearchService.VisualResult(List.of()));
        var t=tool();for(int i=0;i<3;i++)assertThat(t.searchVisualEvidence("OCR","文字",null,null,null,null,null)).contains("\"items\":[]");
        assertThat(t.searchVisualEvidence("IMAGE","画面",null,null,null,null,null)).contains("TOOL_LIMIT_REACHED");verifyNoInteractions(images);
        verify(search,times(3)).visual(eq(9L),any(),eq(3));verifyNoMoreInteractions(search);
    }
    @Test void rejectsWrongKindOrFabricatedDurationWithoutPublishingCards(){
        var bad=new SearchService.VisualCard(42,"标题",null,null,null,null,new SearchResponse.Match(1200,"TRANSCRIPT",null,1200L,2400L,"文字"));
        when(search.visual(eq(9L),any(),eq(3))).thenReturn(new SearchService.VisualResult(List.of(ocr(0),bad)));
        var t=tool();assertThat(t.searchVisualEvidence("OCR","文字",null,null,null,null,null)).contains("TOOL_UNAVAILABLE");assertThat(t.cards()).isEmpty();
    }
}

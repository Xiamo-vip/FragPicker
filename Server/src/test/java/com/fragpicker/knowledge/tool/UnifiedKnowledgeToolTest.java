package com.fragpicker.knowledge.tool;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.search.*;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.*;
import static com.fragpicker.knowledge.search.UnifiedSearchController.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class UnifiedKnowledgeToolTest {
    final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    final SearchService legacy=mock(SearchService.class);
    final UnifiedRerankService ranked=mock(UnifiedRerankService.class);
    final SearchMapper data=mock(SearchMapper.class);
    final ImageSearchMapper frames=mock(ImageSearchMapper.class);
    final ToolKnowledgeSearch reader=spy(new ToolKnowledgeSearch(ranked,data,frames));
    final SearchResponse.Match speech=new SearchResponse.Match(0,"TRANSCRIPT",0,1000L,2000L,"关闭资源原文");
    HistorySearchTool tool;
    @BeforeEach void setup() {
        tool=new HistoryToolFactory(legacy,json,null,null,null,null,null,null,null,reader).bind(new CurrentUser(9L));
        when(data.evidence(any(),anyString(),anyString(),anyList())).thenReturn(List.of(new SearchChunk(42,0,"TRANSCRIPT",0,1000L,2000L,speech.text(),null)));
        when(ranked.search(eq(9L),any(),eq(3))).thenReturn(result(List.of(point(Channel.HYBRID,null,speech)),Map.of(),"APPLIED"));
    }
    Item point(Channel channel,Long segment,SearchResponse.Match match) {
        return new Item(42,"资源标题","作者",LocalDate.of(2026,10,6),"/api/v1/fragments/42/media?kind=VIDEO",
                "/api/v1/fragments/42/media?kind=COVER",match,List.of(new Evidence(channel,segment,match)),.1);
    }
    Result result(List<Item> items,Map<Channel,String> unavailable,String state) {
        return new Result(items,unavailable,new SearchResponse.Ranking(state,"APPLIED".equals(state)?RerankClient.MODEL:null,items.size(),null),"APPLIED".equals(state)?UnifiedRerankService.POLICY:"RRF");
    }
    String execute(String arguments) { return tool.execute(ToolExecutionRequest.builder().name(HistorySearchTool.SEGMENTS_NAME).arguments(arguments).build()); }
    JsonNode query() throws Exception { return json.readTree(execute("{\"query\":\"资源\"}")); }
    @Test void defaultsToOwnedUnifiedSearchAndPreservesOriginalSpeechCard() throws Exception {
        var out=query();assertThat(out.path("ranking").path("state").asText()).isEqualTo("APPLIED");
        assertThat(out.path("items").get(0).path("citation").asText()).isEqualTo("[资料42#0]");
        assertThat(out.toString()).doesNotContain("media?","userId","embedding");
        assertThat(tool.cards()).hasSize(1);assertThat(tool.cards().getFirst().match()).isEqualTo(speech);
        tool.ensureKnowledgeCurrent();verify(ranked).search(eq(9L),any(),eq(3));verifyNoInteractions(legacy);
    }
    @Test void hardFiltersAreForwardedWithoutModelOwner() {
        assertThat(execute("{\"query\":\"资源\",\"fromDate\":\"2026-10-01\",\"toDate\":\"2026-10-06\",\"category\":\"LEARNING\",\"author\":\"老师\",\"keyword\":\"资源\"}")).contains("OK");
        verify(ranked).search(eq(9L),argThat(r->"老师".equals(r.author()) && "资源".equals(r.keyword()) && LocalDate.of(2026,10,1).equals(r.fromDate()) && r.limit()==5),eq(3));
    }
    @Test void rejectsInjectedMalformedAndUnknownModeBeforeDatabaseAndCountsOnce() {
        for(String args:List.of("{\"query\":\"资源\",\"userId\":1}","{\"query\":\"资源\",\"retrievalMode\":3}","{\"query\":\"资源\",\"retrievalMode\":\"RANDOM\"}","{\"query\":\"资源\",\"query\":\"另一个\"}","{\"query\":\"资源\"} {}")) {
            var fresh=new HistoryToolFactory(legacy,json,null,null,null,null,null,null,null,reader).bind(new CurrentUser(9L));
            assertThat(fresh.execute(ToolExecutionRequest.builder().name(HistorySearchTool.SEGMENTS_NAME).arguments(args).build())).contains("INVALID_TOOL_ARGUMENTS");
            assertThat(fresh.calls()).isOne();assertThat(fresh.cards()).isEmpty();
        }
        verifyNoInteractions(ranked,data);
    }
    @Test void explicitHybridRemainsOriginalReadOnlyBaseline() {
        when(legacy.hybridSegments(eq(9L),any(),eq(3))).thenReturn(new SearchResponse(List.of(),0));
        assertThat(execute("{\"query\":\"资源\",\"retrievalMode\":\"HYBRID\"}")).contains("OK");
        verify(legacy).hybridSegments(eq(9L),any(),eq(3));verifyNoInteractions(ranked);
    }
    @Test void sourceNamespacesCannotOverwriteAndRepeatedNotesKeepStableKey() throws Exception {
        var note=new SearchResponse.Match(0,"USER_NOTE",null,1000L,2000L,"我的资源笔记");
        when(data.notes(any(),eq(10))).thenReturn(List.of(new SearchMapper.NoteHit(42,77,1,"资源标题","作者",LocalDate.of(2026,10,6),true,true,1000L,2000L,note.text())));
        when(ranked.search(eq(9L),any(),eq(3))).thenReturn(result(List.of(point(Channel.HYBRID,null,speech),point(Channel.NOTES,77L,note)),Map.of(),"DISABLED"));
        var out=query();var entries=out.path("items");assertThat(entries).hasSize(2);
        String key=entries.get(1).path("citation").asText();assertThat(key).isEqualTo("[资料42#2000000000]");
        assertThat(entries.get(1).path("sourceChunkOrdinal").asInt()).isZero();
        assertThat(entries.get(1).path("segmentId").asLong()).isEqualTo(77);
        assertThat(entries.get(1).path("evidenceStatus").asText()).isEqualTo("PERSONAL_NOTE_NOT_VIDEO_PROOF");
        assertThat(query().path("items").get(1).path("citation").asText()).isEqualTo(key);
        assertThat(tool.cards()).hasSize(2);assertThat(tool.resolve("[资料42#0]").match()).isEqualTo(speech);
        tool.ensureKnowledgeCurrent();
        when(data.notes(any(),eq(10))).thenReturn(List.of());
        assertThatThrownBy(tool::ensureKnowledgeCurrent).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_SOURCE_CHANGED"));
    }
    @Test void changedTranscriptFailsFinalFenceWithoutAnotherModelOrSearch() throws Exception {
        query();when(data.evidence(any(),anyString(),anyString(),anyList())).thenReturn(List.of());
        assertThatThrownBy(tool::ensureKnowledgeCurrent).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_SOURCE_CHANGED"));
        verify(ranked,times(1)).search(anyLong(),any(),anyInt());
    }
    @Test void failedEvidenceProjectionPublishesNoCardsOrProofs() {
        when(data.evidence(any(),anyString(),anyString(),anyList())).thenReturn(List.of());
        assertThat(execute("{\"query\":\"资源\"}")).contains("SEARCH_INDEX_CHANGED");assertThat(tool.cards()).isEmpty();
        tool.ensureKnowledgeCurrent();
    }
    @Test void partialFallbackIsExplicitAndSharedBudgetRemainsThree() throws Exception {
        when(ranked.search(eq(9L),any(),eq(3))).thenReturn(result(List.of(point(Channel.HYBRID,null,speech)),Map.of(Channel.IMAGES,"VISUAL_UNAVAILABLE"),"FALLBACK"));
        var out=query();assertThat(out.path("partial").asBoolean()).isTrue();assertThat(out.path("notExhaustive").asBoolean()).isTrue();
        assertThat(out.path("ranking").path("state").asText()).isEqualTo("FALLBACK");assertThat(out.path("policy").asText()).isEqualTo("RRF");
        query();query();assertThat(execute("{\"query\":\"资源\"}")).contains("TOOL_LIMIT_REACHED");verify(ranked,times(3)).search(anyLong(),any(),anyInt());
    }
    @Test void capsSourcesAtFiveDeduplicatesExactEvidenceAndKeepsProofOwnerBound() {
        var points=new ArrayList<Item>();points.add(point(Channel.HYBRID,null,speech));points.add(point(Channel.HYBRID,null,speech));
        var chunks=new ArrayList<SearchChunk>();
        for(int i=0;i<8;i++) {var m=new SearchResponse.Match(i,"TRANSCRIPT",i,1000L+i*10000,2000L+i*10000,"原文"+i);points.add(point(Channel.HYBRID,null,m));chunks.add(new SearchChunk(42,i,"TRANSCRIPT",i,m.startMs(),m.endMs(),m.text(),null));}
        points.removeFirst();points.removeFirst();points.addFirst(points.getFirst());
        when(data.evidence(any(),anyString(),anyString(),anyList())).thenReturn(chunks);
        when(ranked.search(eq(9L),any(),eq(3))).thenReturn(result(points,Map.of(),"APPLIED"));
        var reading=reader.read(9,new SearchRequest("资源",null,null,null,null,null,5));assertThat(reading.entries()).hasSize(5);
        assertThat(reader.current(10,reading.proof())).isFalse();assertThat(reader.current(9,reading.proof())).isTrue();
        assertThat(reading.proof().toString()).doesNotContain("资源","原文");
    }
    @Test void oversizedResultIsAtomicAndInvalidSourceDoesNotLeak() throws Exception {
        when(ranked.search(eq(9L),any(),eq(3))).thenReturn(result(List.of(point(Channel.HYBRID,null,speech)),Map.of(Channel.IMAGES,"x".repeat(17000)),"FALLBACK"));
        assertThat(query().path("errorCode").asText()).isEqualTo("TOOL_RESULT_TOO_LARGE");assertThat(tool.cards()).isEmpty();tool.ensureKnowledgeCurrent();
    }
    @Test void visualChannelsKeepDistinctIndirectStatusAndExactFrameFence() throws Exception {
        var ocr=new SearchResponse.Match(1000,"OCR",null,1000L,null,"画面原始文字");
        var image=new SearchResponse.Match(1000,"IMAGE_SIMILARITY",null,1000L,null,"相似画面 · 画面文字：画面原始文字");
        when(data.visual(any(),eq(10))).thenReturn(List.of(new SearchMapper.VisualHit(42,"标题","作者",LocalDate.of(2026,10,6),true,1000L,"画面原始文字")));
        when(frames.proofs(any(),anyList())).thenReturn(List.of(new ImageSearchMapper.Proof(42,1000,"frame-sha","vector-sha","clip-model","OK","画面原始文字")));
        when(ranked.search(eq(9L),any(),eq(3))).thenReturn(result(List.of(point(Channel.SCREEN,null,ocr),point(Channel.IMAGES,null,image)),Map.of(),"NO_TEXT_EVIDENCE"));
        var entries=query().path("items");assertThat(entries).hasSize(2);
        assertThat(entries.get(0).path("evidenceStatus").asText()).isEqualTo("MACHINE_OCR_REQUIRES_REVIEW");
        assertThat(entries.get(1).path("evidenceStatus").asText()).isEqualTo("VISUAL_CANDIDATE_NOT_PROOF");
        assertThat(entries.get(0).path("citation")).isNotEqualTo(entries.get(1).path("citation"));
        assertThat(tool.cards()).allSatisfy(c->assertThat(c.match().endMs()).isNull());tool.ensureKnowledgeCurrent();
        when(frames.proofs(any(),anyList())).thenReturn(List.of(new ImageSearchMapper.Proof(42,1000,"changed-frame","vector-sha","clip-model","OK","画面原始文字")));
        assertThatThrownBy(tool::ensureKnowledgeCurrent).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_SOURCE_CHANGED"));
    }
    @Test void previewsAreUnicodeSafeWhileTrustedCardsKeepFullOriginalText() throws Exception {
        String full="😀".repeat(600);
        var match=new SearchResponse.Match(0,"TRANSCRIPT",0,1000L,2000L,full);
        when(data.evidence(any(),anyString(),anyString(),anyList())).thenReturn(List.of(new SearchChunk(42,0,"TRANSCRIPT",0,1000L,2000L,full,null)));
        when(ranked.search(eq(9L),any(),eq(3))).thenReturn(result(List.of(point(Channel.HYBRID,null,match)),Map.of(),"APPLIED"));
        var row=query().path("items").get(0);assertThat(row.path("snippet").asText()).isEqualTo("😀".repeat(480));
        assertThat(row.path("snippetTruncated").asBoolean()).isTrue();assertThat(tool.cards().getFirst().match().text()).isEqualTo(full);
    }
    @Test void operationalTraceContainsOnlyFixedRetrievalMetadata() throws Exception {
        var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(HistorySearchTool.class);
        var capture=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        capture.start();logger.addAppender(capture);
        try {query();assertThat(capture.list).hasSize(1);
            assertThat(capture.list.getFirst().getFormattedMessage()).isEqualTo("knowledge_tool_read mode=UNIFIED_RERANK ranking=APPLIED policy=TEXT_SLOTS_VISUAL_ANCHORED sources=1 partial=false");
            assertThat(capture.list.getFirst().getFormattedMessage()).doesNotContain("关闭资源原文","资源标题","作者","42","userId");
        }finally{logger.detachAppender(capture);capture.stop();}
    }
}

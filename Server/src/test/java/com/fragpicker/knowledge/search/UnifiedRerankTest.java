package com.fragpicker.knowledge.search;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.apache.ibatis.session.Configuration;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import static com.fragpicker.knowledge.search.UnifiedSearchController.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class UnifiedRerankTest {
    SearchService search=mock(SearchService.class);
    ImageSearchService images=mock(ImageSearchService.class);
    SearchMapper data=mock(SearchMapper.class);
    ImageSearchMapper frames=mock(ImageSearchMapper.class);
    RerankClient client=mock(RerankClient.class);
    @SuppressWarnings("unchecked") ObjectProvider<RerankClient> provider=mock(ObjectProvider.class);
    SearchRequest request=new SearchRequest("query",null,null,null,null,null,10);
    UnifiedRerankService service;
    static final LocalDate DATE=LocalDate.of(2026,10,6);
    @BeforeEach void setup() {
        when(provider.getIfAvailable()).thenReturn(client);when(client.candidates()).thenReturn(16);
        when(search.hybridSegments(anyLong(),any(),anyInt())).thenReturn(new SearchResponse(List.of(),0));
        when(search.notes(anyLong(),any(),anyInt())).thenReturn(new SearchService.NoteResult(List.of()));
        when(search.visual(anyLong(),any(),anyInt())).thenReturn(new SearchService.VisualResult(List.of()));
        when(images.search(anyLong(),any(),anyInt())).thenReturn(new ImageSearchService.Result(List.of(),0));
        service=new UnifiedRerankService(search,images,data,frames,provider,new SearchProperties(100,Duration.ofSeconds(10),.4,.1));
    }
    SearchResponse.Match note(String text) {return new SearchResponse.Match(0,"USER_NOTE",null,1000L,2000L,text);}
    void notes(long... ids) {
        var cards=new ArrayList<SearchService.NoteCard>();var rows=new ArrayList<SearchMapper.NoteHit>();
        for(long id:ids) {
            cards.add(new SearchService.NoteCard(id,100+id,"title",null,DATE,"video",null,note("query "+id)));
            rows.add(new SearchMapper.NoteHit(id,100+id,1,"title",null,DATE,true,false,1000,2000,"query "+id));
        }
        when(search.notes(anyLong(),any(),anyInt())).thenReturn(new SearchService.NoteResult(cards));
        when(data.notes(any(),anyInt())).thenReturn(rows);
    }
    void image(long id,String ocr) {
        var match=new SearchResponse.Match(1000,"IMAGE_SIMILARITY",null,1000L,null,
                ocr==null?"相似画面 · 请回看原片核对":"相似画面 · 画面文字："+ocr);
        when(images.search(anyLong(),any(),anyInt())).thenReturn(new ImageSearchService.Result(
                List.of(new ImageSearchService.Card(id,"image",null,DATE,"video",null,.9,match)),1));
        when(frames.proofs(any(),anyList())).thenReturn(List.of(new ImageSearchMapper.Proof(id,1000,"sha","vector","clip","OK",ocr)));
    }
    Result baseline() {return new UnifiedSearchController(search,images).unified(new CurrentUser(7L),request,3).getBody();}
    @Test void defaultRemainsRrfWithoutAnyModelOrProofQuery() {
        notes(1,2);var result=baseline();
        assertThat(result.items()).extracting(Item::fragmentId).containsExactly(1L,2L);
        assertThat(result.ranking().state()).isEqualTo("NOT_REQUESTED");
        verifyNoInteractions(client,frames,data);
    }
    @Test void oldConstructorReportsDisabledAndKeepsBaseline() {
        notes(1,2);var base=baseline();
        var result=new UnifiedSearchController(search,images).unified(new CurrentUser(7L),request,3,Mode.LOCAL_RERANK).getBody();
        assertThat(result.items()).isEqualTo(base.items());assertThat(result.ranking().state()).isEqualTo("DISABLED");
    }
    @Test void disabledServiceAndEmptyLibraryNeverCallModel() {
        when(provider.getIfAvailable()).thenReturn(null);
        var disabled=new UnifiedRerankService(search,images,data,frames,provider,new SearchProperties(100,Duration.ofSeconds(10),.4,.1));
        assertThat(disabled.search(7,request,3).ranking().state()).isEqualTo("DISABLED");
        assertThat(service.search(7,request,3).ranking().state()).isEqualTo("EMPTY");verifyNoInteractions(client);
    }
    @Test void reordersFinalTextSlotsButPreservesPureImageAnchorAndOriginalRrfScores() {
        notes(1,2);image(3,null);var base=baseline();
        assertThat(base.items()).extracting(Item::fragmentId).containsExactly(1L,3L,2L);
        when(client.score(anyString(),anyList(),anyLong())).thenReturn(new double[]{.1,.9});
        var result=service.search(7,request,3);
        assertThat(result.items()).extracting(Item::fragmentId).containsExactly(2L,3L,1L);
        assertThat(result.policy()).isEqualTo(UnifiedRerankService.POLICY);
        for(var item:result.items()) {
            var old=base.items().stream().filter(i->i.fragmentId()==item.fragmentId()).findFirst().orElseThrow();
            assertThat(item.score()).isEqualTo(old.score());assertThat(item.match()).isEqualTo(old.match());
            assertThat(item.evidence()).isEqualTo(old.evidence());
        }
        assertThat(result.items().get(1).rerankScore()).isNull();
        verify(client).score(eq("query"),eq(List.of("query 1","query 2")),anyLong());
    }
    @Test void imagePlaceholderAloneDoesNotBecomeQueryOrTextEvidence() {
        image(3,null);var result=service.search(7,request,3);
        assertThat(result.ranking().state()).isEqualTo("NO_TEXT_EVIDENCE");
        verify(client,never()).score(anyString(),anyList(),anyLong());
    }
    @Test void imageWithActualOcrUsesOnlySourceText() {
        image(3,"真实画面文字");when(client.score(anyString(),anyList(),anyLong())).thenReturn(new double[]{.8});
        assertThat(service.search(7,request,3).ranking().state()).isEqualTo("APPLIED");
        verify(client).score(eq("query"),eq(List.of("真实画面文字")),anyLong());
    }
    @Test void failedOcrCannotEnterDocument() {
        image(3,null);when(frames.proofs(any(),anyList())).thenReturn(List.of(
                new ImageSearchMapper.Proof(3,1000,"sha","vector","clip","FAILED",null)));
        assertThat(service.search(7,request,3).ranking().state()).isEqualTo("NO_TEXT_EVIDENCE");
    }
    @Test void fallbackIsExactBaselineIncludingUnavailableChannelsAndRevalidation() {
        notes(1,2);when(images.search(anyLong(),any(),anyInt())).thenThrow(
                new ApiException(HttpStatus.SERVICE_UNAVAILABLE,"IMAGE_SEARCH_DISABLED","disabled"));
        var base=baseline();when(client.score(anyString(),anyList(),anyLong())).thenThrow(new RerankClient.Failure("TIMEOUT"));
        var result=service.search(7,request,3);assertThat(result.items()).isEqualTo(base.items());
        assertThat(result.unavailable()).isEqualTo(base.unavailable());assertThat(result.policy()).isEqualTo("RRF");
        assertThat(result.ranking()).isEqualTo(new SearchResponse.Ranking("FALLBACK",null,2,"TIMEOUT"));
        verify(data,times(2)).notes(any(),eq(10));
    }
    @Test void missingOrForeignNoteFailsClosedBeforeInferenceAndPermitIsReleased() {
        notes(1);when(data.notes(any(),anyInt())).thenReturn(List.of());
        assertThatThrownBy(()->service.search(7,request,3)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("SEARCH_INDEX_CHANGED"));
        verify(client,never()).score(anyString(),anyList(),anyLong());
        notes(1);when(client.score(anyString(),anyList(),anyLong())).thenReturn(new double[]{.8});
        assertThat(service.search(7,request,3).ranking().state()).isEqualTo("APPLIED");
    }
    @Test void sourceChangeAfterModelFailureIsNotMaskedByFallback() {
        notes(1);when(data.notes(any(),anyInt())).thenReturn(List.of(new SearchMapper.NoteHit(1,101,1,"title",null,DATE,true,false,1000,2000,"query 1")),List.of());
        when(client.score(anyString(),anyList(),anyLong())).thenThrow(new RerankClient.Failure("UNAVAILABLE"));
        assertThatThrownBy(()->service.search(7,request,3)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("SEARCH_INDEX_CHANGED"));
    }
    @Test void imageVectorChangeAfterInferenceFailsClosed() {
        image(3,"文字");var old=new ImageSearchMapper.Proof(3,1000,"sha","vector","clip","OK","文字");
        when(frames.proofs(any(),anyList())).thenReturn(List.of(old),List.of(old),List.of(new ImageSearchMapper.Proof(3,1000,"sha","changed","clip","OK","文字")));
        when(client.score(anyString(),anyList(),anyLong())).thenReturn(new double[]{.8});
        assertThatThrownBy(()->service.search(7,request,3)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("SEARCH_INDEX_CHANGED"));
    }
    @Test void boundedCandidatePrefixAndVideoLimitAreAppliedAfterRanking() {
        notes(1,2,3);when(client.candidates()).thenReturn(2);
        when(client.score(anyString(),anyList(),anyLong())).thenReturn(new double[]{.1,.9});
        request=new SearchRequest("query",null,null,null,null,null,1);
        assertThat(service.search(7,request,1).items()).extracting(Item::fragmentId).containsExactly(2L);
        verify(client).score(eq("query"),eq(List.of("query 1","query 2")),anyLong());
    }
    @Test void preservesMergedTranscriptAndAllFourChannelsAtOneTimestamp() {
        notes(1);image(1,"query OCR");
        var match=new SearchResponse.Match(1,"TRANSCRIPT",1,500L,2500L,"before anchor after");
        // All evidence meets at the same actual timestamp; primary range remains transcript range.
        match=new SearchResponse.Match(1,"TRANSCRIPT",1,1000L,2500L,"before anchor after");
        var hit=new SearchResponse.Hit(1,"title",null,DATE,"",List.of(),"video",null,1,1,false,match);
        when(search.hybridSegments(anyLong(),any(),anyInt())).thenReturn(new SearchResponse(List.of(hit),3));
        when(data.evidence(any(),anyString(),anyString(),anyList())).thenReturn(List.of(
                new SearchChunk(1,0,"TRANSCRIPT",0,1000L,1400L,"before",null),
                new SearchChunk(1,1,"TRANSCRIPT",1,1500L,1900L,"anchor",null),
                new SearchChunk(1,2,"TRANSCRIPT",2,2000L,2500L,"after",null)));
        var ocr=new SearchResponse.Match(1000,"OCR",null,1000L,null,"query OCR");
        when(search.visual(anyLong(),any(),anyInt())).thenReturn(new SearchService.VisualResult(List.of(new SearchService.VisualCard(1,"title",null,DATE,"video",null,ocr))));
        when(data.visual(any(),anyInt())).thenReturn(List.of(new SearchMapper.VisualHit(1,"title",null,DATE,false,1000,"query OCR")));
        when(client.score(anyString(),anyList(),anyLong())).thenReturn(new double[]{.9});
        var item=service.search(7,request,3).items().getFirst();assertThat(item.match()).isEqualTo(match);
        assertThat(item.evidence()).extracting(Evidence::channel).containsExactly(Channel.HYBRID,Channel.NOTES,Channel.SCREEN,Channel.IMAGES);
        verify(client).score(eq("query"),eq(List.of("before anchor after\n\nquery 1\n\nquery OCR")),anyLong());
    }
    @Test void proofsBindAllFiltersAndNeverInterpolateOwnerOrKeys() {
        var config=new Configuration();config.addMapper(ImageSearchMapper.class);
        var req=new SearchRequest("query",DATE,DATE,com.fragpicker.knowledge.EnrichmentResult.Category.LEARNING,"author","word",10,"CUSTOM","intent","BILIBILI",123L);
        var sql=config.getMappedStatement(ImageSearchMapper.class.getName()+".proofs").getBoundSql(Map.of("scope",SearchService.validate(7,req),"keys",List.of(new ImageSearchMapper.FrameKey(9,1000))));
        assertThat(sql.getSql()).contains("e.user_id=?","learning_topic_fragments","f.source_host","ocr_status='OK'","SHA2(e.vector_bytes,256)").doesNotContain("b23.tv");
        assertThat(sql.getParameterMappings()).extracting(p->p.getProperty()).contains("scope.userId","scope.topicId","scope.fromDate","scope.toDate","scope.category","scope.author","scope.keyword","scope.intentKind","scope.intentKeyword");
    }
    @Test void busyCallsAreRejectedWithoutStartingSecondCollection() throws Exception {
        notes(1);var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
        when(client.score(anyString(),anyList(),anyLong())).thenAnswer(c->{entered.countDown();assertThat(release.await(5,TimeUnit.SECONDS)).isTrue();return new double[]{.8};});
        try(var executor=Executors.newSingleThreadExecutor()) {
            var first=executor.submit(()->service.search(7,request,3));assertThat(entered.await(5,TimeUnit.SECONDS)).isTrue();
            try { assertThatThrownBy(()->service.search(7,request,3)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("SEARCH_BUSY")); }
            finally {release.countDown();}
            assertThat(first.get(5,TimeUnit.SECONDS).ranking().state()).isEqualTo("APPLIED");
        }
    }
}

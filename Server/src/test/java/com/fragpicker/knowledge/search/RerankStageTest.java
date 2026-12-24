package com.fragpicker.knowledge.search;

import com.fragpicker.common.api.ApiException;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class RerankStageTest {
    private final SearchMapper data = mock(SearchMapper.class);
    private final RerankClient client = mock(RerankClient.class);
    private final SearchScope scope = new SearchScope(7,"query",null,null,null,null,null,10);
    private SearchChunk row(long id) { return new SearchChunk(id,0,"TRANSCRIPT",0,1000L,2000L,"owned-"+id,null); }
    private List<HybridIndex.Candidate> hits() { return List.of(new HybridIndex.Candidate(row(1),.8,.9,false),new HybridIndex.Candidate(row(2),.6,.7,true)); }
    @BeforeEach void setup() {
        when(client.candidates()).thenReturn(2); when(client.score(anyString(),anyList(),anyLong())).thenReturn(new double[]{.1,.9});
        when(data.stamps(any(),anyString(),anyString())).thenReturn(List.of());
        when(data.evidence(any(),anyString(),anyString(),anyList())).thenReturn(List.of(row(1),row(2)));
    }
    private RerankStage.Outcome apply() { return new RerankStage(client).apply(data,scope,hits(),System.nanoTime()+TimeUnit.SECONDS.toNanos(2)); }
    @Test void rechecksOwnedEvidenceBeforeAndAfterInferenceWithoutChangingCitations() {
        var result = apply(); assertThat(result.ranking().state()).isEqualTo("APPLIED");
        assertThat(result.hits()).extracting(HybridIndex.Candidate::score).containsExactly(.55,.95);
        assertThat(result.hits()).extracting(HybridIndex.Candidate::chunk).containsExactly(row(1),row(2));
        var order = inOrder(data,client);
        order.verify(client).candidates(); order.verify(data).stamps(eq(scope),anyString(),anyString());
        order.verify(data).evidence(eq(scope),anyString(),anyString(),eq(List.of(new HybridIndex.Key(1,0),new HybridIndex.Key(2,0))));
        order.verify(client).score(eq("query"),eq(List.of("owned-1","owned-2")),anyLong());
        order.verify(data).evidence(eq(scope),anyString(),anyString(),anyList());
        order.verify(data).stamps(eq(scope),anyString(),anyString());
    }
    @Test void disabledAndEmptyNeverSendTextToWorker() {
        assertThat(new RerankStage(null).apply(data,scope,hits(),0).ranking().state()).isEqualTo("DISABLED");
        assertThat(new RerankStage(client).apply(data,scope,List.of(),0).ranking().state()).isEqualTo("EMPTY");
        verifyNoInteractions(data); verify(client,never()).score(anyString(),anyList(),anyLong());
    }
    @Test void unavailablePreservesExactBaselineScoresAndStillRechecksSources() {
        when(client.score(anyString(),anyList(),anyLong())).thenThrow(new RerankClient.Failure("TIMEOUT"));
        var result = apply(); assertThat(result.hits()).isEqualTo(hits());
        assertThat(result.ranking()).isEqualTo(new SearchResponse.Ranking("FALLBACK",null,2,"TIMEOUT"));
        verify(data,times(2)).evidence(eq(scope),anyString(),anyString(),anyList());
    }
    @Test void changedOrForeignMissingEvidenceNeverSentToWorker() {
        when(data.evidence(any(),anyString(),anyString(),anyList())).thenReturn(List.of(row(1)));
        assertThatThrownBy(this::apply).isInstanceOf(ApiException.class).hasMessageNotContaining("owned");
        verify(client,never()).score(anyString(),anyList(),anyLong());
    }
    @Test void changesDuringInferenceNeverReturnedEvenWhenInferenceFails() {
        when(data.evidence(any(),anyString(),anyString(),anyList())).thenReturn(List.of(row(1),row(2)),List.of(row(1)));
        when(client.score(anyString(),anyList(),anyLong())).thenThrow(new RerankClient.Failure("UNAVAILABLE"));
        assertThatThrownBy(this::apply).isInstanceOf(ApiException.class);
    }
    @Test void checksSourceTextTimeAndManifestNotJustIds() {
        when(data.evidence(any(),anyString(),anyString(),anyList())).thenReturn(List.of(row(1),
                new SearchChunk(2,0,"TRANSCRIPT",0,1001L,2000L,"owned-2",null)));
        assertThatThrownBy(this::apply).isInstanceOf(ApiException.class);
        when(data.evidence(any(),anyString(),anyString(),anyList())).thenReturn(List.of(row(1),row(2)));
        when(data.stamps(any(),anyString(),anyString())).thenReturn(List.of(),List.of(new SearchMapper.Stamp(2,1,null,"new")));
        assertThatThrownBy(this::apply).isInstanceOf(ApiException.class);
    }
    @Test void boundedPrefixReranksWithoutDroppingUnscoredTail() {
        when(client.candidates()).thenReturn(1);
        when(client.score(anyString(),anyList(),anyLong())).thenReturn(new double[]{0});
        when(data.evidence(any(),anyString(),anyString(),anyList())).thenReturn(List.of(row(1)));
        var result=apply(); assertThat(result.hits()).hasSize(2);
        assertThat(result.hits().get(0).score()).isEqualTo(.5);
        assertThat(result.hits().get(1).score()).isEqualTo(.49*.6);
        assertThat(result.ranking().candidates()).isEqualTo(1);
        verify(client).score(eq("query"),eq(List.of("owned-1")),anyLong());
    }
}

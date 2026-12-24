package com.fragpicker.knowledge.search;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import com.fragpicker.knowledge.index.VectorCodec;
import dev.langchain4j.data.embedding.Embedding;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class RerankServiceTest {
    private SearchMapper data;
    private RerankClient client;
    private SearchService service;
    private final SearchRequest request = new SearchRequest("query",null,null,null,null,null,10);
    private SearchChunk chunk(long id) {
        float[] vector=new float[512];vector[0]=1;
        return new SearchChunk(id,0,"TRANSCRIPT",0,1000L,2000L,"query "+id,VectorCodec.encode(vector));
    }
    @BeforeEach void setup() {
        data=mock(SearchMapper.class);client=mock(RerankClient.class);var embeddings=mock(LocalEmbeddingService.class);
        float[] vector=new float[512];vector[0]=1;when(embeddings.embedQuery(anyString())).thenReturn(Embedding.from(vector));
        when(data.countChunks(any(),anyString(),anyString())).thenReturn(2L);
        when(data.stamps(any(),anyString(),anyString())).thenReturn(List.of(new SearchMapper.Stamp(1,1,null,"v"),new SearchMapper.Stamp(2,1,null,"v")));
        when(data.page(any(),anyString(),anyString(),eq(0L),eq(-1),anyInt())).thenReturn(List.of(chunk(1),chunk(2)));
        when(data.page(any(),anyString(),anyString(),eq(2L),eq(0),anyInt())).thenReturn(List.of());
        when(data.evidence(any(),anyString(),anyString(),anyList())).thenAnswer(call -> {
            List<HybridIndex.Key> keys=call.getArgument(3);
            return keys.stream().map(key->chunk(key.fragmentId())).toList();
        });
        when(data.card(any(),anyString(),anyString(),anyLong())).thenAnswer(call->new SearchCard(call.getArgument(3),"title",null,LocalDate.of(2026,10,6),"summary","[\"LEARNING\"]",false,false,null));
        when(client.candidates()).thenReturn(16);
        service=new SearchService(data,embeddings,new SearchProperties(100,Duration.ofSeconds(10),.4,.1),new ObjectMapper(),new RerankStage(client));
    }
    @AfterEach void close() throws Exception { service.releaseIndex(); }
    @Test void legacyModeDoesNotInvokeRerankerEvenWhenClientExists() {
        var response=service.hybridSegments(7,request,3);
        assertThat(response.items()).hasSize(2);assertThat(response.ranking().state()).isEqualTo("NOT_REQUESTED");
        verifyNoInteractions(client);
    }
    @Test void modelFailurePreservesFullBaselineOrderScoresAndPublicFallbackMetadata() {
        var baseline=service.hybridSegments(7,request,3);
        when(client.score(anyString(),anyList(),anyLong())).thenThrow(new RerankClient.Failure("UNAVAILABLE"));
        var response=service.rerankedSegments(7,request,3);
        assertThat(response.items()).isEqualTo(baseline.items());
        assertThat(response.ranking()).isEqualTo(new SearchResponse.Ranking("FALLBACK",null,2,"UNAVAILABLE"));
    }
    @Test void successfulModelScoresActuallyChangeReturnedOrderNotJustMetadata() {
        var baseline=service.hybridSegments(7,request,3);
        long previous=baseline.items().getFirst().fragmentId();
        when(client.score(anyString(),anyList(),anyLong())).thenAnswer(call->{
            List<String> docs=call.getArgument(1);return docs.stream().mapToDouble(text->text.equals("query "+previous)?0:1).toArray();
        });
        var ranked=service.rerankedSegments(7,request,3);
        assertThat(ranked.ranking().state()).isEqualTo("APPLIED");
        assertThat(ranked.items()).hasSize(2);assertThat(ranked.items().getFirst().fragmentId()).isNotEqualTo(previous);
        assertThat(ranked.items()).extracting(SearchResponse.Hit::match).containsExactlyInAnyOrderElementsOf(baseline.items().stream().map(SearchResponse.Hit::match).toList());
        assertThat(service.hybridSegments(7,request,3).items()).isEqualTo(baseline.items());
    }
}

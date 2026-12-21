package com.fragpicker.knowledge;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.knowledge.claim.*;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClaimComparisonTest {
    private static final ObjectMapper JSON=new ObjectMapper();
    private static final String TEXT="小表可以顺序扫描。";
    private ClaimContent claim(){return new ClaimContent("检索策略","可以顺序扫描",List.of("小表"),List.of(),"TRANSCRIPT",0,TEXT);}
    private ClaimComparison.Context context(){return new ClaimComparison.Context(List.of(new ClaimComparison.Prior(7,1,2,claim(),"a".repeat(64))),"HYBRID");}
    private ClaimComparison.Candidate candidate(ClaimComparison.Kind kind){return new ClaimComparison.Candidate(0,7,kind,"比较两侧明确陈述及其适用条件，不是事实裁决。",TEXT,TEXT);}
    private String answer(List<ClaimComparison.Candidate> relations)throws Exception{return JSON.writeValueAsString(Map.of("summary","检索策略","points",List.of("核对条件"),"categories",List.of("TECHNOLOGY"),"displayTitle","检索策略","introduction","考虑条件","claims",List.of(claim()),"claimRelations",relations));}
    private KnowledgeSource source(){return new KnowledgeSource("检索策略",null,"伪造历史来源",TEXT,"[]");}
    private List<KnowledgeSample> samples(){return List.of(new KnowledgeSample("TRANSCRIPT",0,1,10,TEXT));}
    private ChatModel model(String reply){var m=mock(ChatModel.class);when(m.chat(any(ChatRequest.class))).thenReturn(ChatResponse.builder().aiMessage(AiMessage.from(reply)).build());return m;}
    @Test void fiveKindsComeFromTheModelWithTwoVerifiedQuotesInOneExistingCall()throws Exception{
        for(var kind:ClaimComparison.Kind.values()){
            var m=model(answer(List.of(candidate(kind))));var output=new KnowledgeEnricher(m,JSON,false,true,true).enrichComparing(source(),samples(),context(),m::chat);
            assertThat(output.claimExtraction().relations()).containsExactly(candidate(kind));var request=org.mockito.ArgumentCaptor.forClass(ChatRequest.class);verify(m,times(1)).chat(request.capture());
            String system=((SystemMessage)request.getValue().messages().getFirst()).text();assertThat(system).contains("条件视为未知","INSUFFICIENT","不判定作者错误");
            var input=JSON.readTree(((UserMessage)request.getValue().messages().getLast()).singleText());assertThat(input.path("priorClaims").get(0).fieldNames()).toIterable().containsExactlyInAnyOrder("id","revision","content");
            assertThat(request.getValue().toolSpecifications()).isNullOrEmpty();assertThat(output.toString()).doesNotContain(TEXT);
        }
    }
    @Test void inventedPriorOrEvidenceCannotBeReplacedWithGenericKnowledge()throws Exception{
        for(var c:List.of(new ClaimComparison.Candidate(0,8,ClaimComparison.Kind.AGREEMENT,"说明",TEXT,TEXT),new ClaimComparison.Candidate(0,7,ClaimComparison.Kind.AGREEMENT,"说明",TEXT,"资料没有这句话"))){
            var m=model(answer(List.of(c)));assertThatThrownBy(()->new KnowledgeEnricher(m,JSON,false,true,true).enrichComparing(source(),samples(),context(),m::chat)).isInstanceOf(EnrichmentFailure.class);
        }
    }
    @Test void strictSchemaRejectsBadIndexFractionExtraConfidenceDuplicatesAndMissingQuotes()throws Exception{
        var parser=new KnowledgeEnricher(mock(ChatModel.class),JSON,false,true,true);
        for(String mode:List.of("index","fraction","extra","duplicate","quote","kind")){
            var n=(com.fasterxml.jackson.databind.node.ObjectNode)JSON.readTree(answer(List.of(candidate(ClaimComparison.Kind.AGREEMENT))));var item=(com.fasterxml.jackson.databind.node.ObjectNode)n.path("claimRelations").get(0);
            switch(mode){case "index"->item.put("newClaimIndex",1);case "fraction"->item.put("priorClaimId",7.5);case "extra"->item.put("confidence",1);case "duplicate"->((com.fasterxml.jackson.databind.node.ArrayNode)n.path("claimRelations")).add(item.deepCopy());case "quote"->item.remove("newQuote");case "kind"->item.put("kind","AUTHOR_IS_WRONG");}
            assertThatThrownBy(()->parser.parse(n.toString())).isInstanceOf(EnrichmentFailure.class);
        }
    }
    @Test void missingRelationsIsNotCompletedAndEmptyHistoryCannotAcceptAClaimedRelation()throws Exception{
        var n=(com.fasterxml.jackson.databind.node.ObjectNode)JSON.readTree(answer(List.of()));n.remove("claimRelations");var missing=model(n.toString());
        assertThatThrownBy(()->new KnowledgeEnricher(missing,JSON,false,true,true).enrichComparing(source(),samples(),context(),missing::chat)).isInstanceOf(EnrichmentFailure.class);
        var model=model(answer(List.of(candidate(ClaimComparison.Kind.AGREEMENT))));
        assertThatThrownBy(()->new KnowledgeEnricher(model,JSON,false,true,true).enrichComparing(source(),samples(),ClaimComparison.Context.none(),model::chat)).isInstanceOf(EnrichmentFailure.class);
        var empty=model(answer(List.of()));assertThat(new KnowledgeEnricher(empty,JSON,false,true,true).enrichComparing(source(),samples(),ClaimComparison.Context.none(),empty::chat).claimExtraction().relations()).isEmpty();
    }
    @Test void defaultDropsUnsolicitedRelationsAndDoesNotExposePriorContext()throws Exception{
        var m=model(answer(List.of(candidate(ClaimComparison.Kind.AGREEMENT))));var output=new KnowledgeEnricher(m,JSON,false,true).enrichComparing(source(),samples(),context(),m::chat);
        assertThat(output.claimExtraction().relations()).isNull();var request=org.mockito.ArgumentCaptor.forClass(ChatRequest.class);verify(m).chat(request.capture());
        assertThat(((UserMessage)request.getValue().messages().getLast()).singleText()).doesNotContain("priorClaims");
    }
    @Test void comparesOnlyWhenExtractionEnabledAndRejectsLegacyUnlocatedInputBeforeCall(){
        var m=mock(ChatModel.class);assertThatThrownBy(()->new KnowledgeEnricher(m,JSON,false,false,true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new KnowledgeEnricher(m,JSON,false,true,true).enrich(source(),List.of(TEXT))).isInstanceOf(EnrichmentFailure.class);verifyNoInteractions(m);
        assertThatThrownBy(()->new ClaimComparison.Context(Collections.nCopies(2,context().items().getFirst()),"HYBRID")).isInstanceOf(IllegalArgumentException.class);
    }
}

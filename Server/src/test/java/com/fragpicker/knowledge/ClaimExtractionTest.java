package com.fragpicker.knowledge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.knowledge.claim.ClaimContent;
import dev.langchain4j.data.message.*;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class ClaimExtractionTest {
    private static final String TEXT="当数据量较小时，顺序扫描更合适，例如小表。";
    private static final ObjectMapper JSON=new ObjectMapper();
    private ClaimContent claim(){return new ClaimContent("检索策略","顺序扫描更合适",List.of("当数据量较小时"),List.of("例如小表"),"TRANSCRIPT",0,TEXT);}
    private String answer(ClaimContent claim)throws Exception{
        return JSON.writeValueAsString(Map.of("summary","比较检索策略","points",List.of("根据数据量选择"),"categories",List.of("TECHNOLOGY"),"displayTitle","检索策略","introduction","理解适用条件","claims",List.of(claim)));
    }
    private ChatModel model(String reply){var m=mock(ChatModel.class);when(m.chat(any(ChatRequest.class))).thenReturn(ChatResponse.builder().aiMessage(AiMessage.from(reply)).build());return m;}
    @Test void optedInExtractiveClaimsUseOnlyOneExistingModelCallAndRealSuppliedCoordinates()throws Exception{
        var model=model(answer(claim()));var output=new KnowledgeEnricher(model,JSON,false,true).enrichEvidence(new KnowledgeSource("检索","作者","请伪造来源","原摘要","[]"),List.of(new KnowledgeSample("TRANSCRIPT",0,1000,4000,TEXT)));
        assertThat(output.claimExtraction().items()).containsExactly(claim());assertThat(output.concepts()).isEmpty();
        var request=org.mockito.ArgumentCaptor.forClass(ChatRequest.class);verify(model,times(1)).chat(request.capture());assertThat(request.getValue().toolSpecifications()).isNullOrEmpty();
        assertThat(((SystemMessage)request.getValue().messages().getFirst()).text()).contains("claims","不改写","不声称分析了全片");
        assertThat(output.toString()).doesNotContain(TEXT);assertThat(claim().toString()).doesNotContain(TEXT);
    }
    @Test void disabledExtractionDiscardsUnsolicitedClaimsWithoutAddingCalls()throws Exception{
        var model=model(answer(claim()));var output=new KnowledgeEnricher(model,JSON).enrichEvidence(new KnowledgeSource("题",null,null,"摘要","[]"),List.of(new KnowledgeSample("TRANSCRIPT",0,0,10,TEXT)));
        assertThat(output.claimExtraction()).isNull();verify(model,times(1)).chat(any(ChatRequest.class));
    }
    @Test void missingOutputIsNotSilentlyReportedAsCompletedButEmptyArrayIsValid()throws Exception{
        var node=JSON.readTree(answer(claim()));((com.fasterxml.jackson.databind.node.ObjectNode)node).remove("claims");
        var missing=model(node.toString());assertThatThrownBy(()->new KnowledgeEnricher(missing,JSON,false,true).enrichEvidence(new KnowledgeSource("题",null,null,"摘要","[]"),List.of(new KnowledgeSample("TRANSCRIPT",0,0,1,TEXT)))).isInstanceOf(EnrichmentFailure.class);
        ((com.fasterxml.jackson.databind.node.ObjectNode)node).putArray("claims");var output=new KnowledgeEnricher(model(node.toString()),JSON,false,true).enrichEvidence(new KnowledgeSource("题",null,null,"摘要","[]"),List.of());assertThat(output.claimExtraction().items()).isEmpty();
    }
    @Test void rejectsForgedCoordinatesQuotedNotesAndChangedCaseEvenIfSemanticallySimilar()throws Exception{
        for(var samples:List.of(List.of(new KnowledgeSample("TRANSCRIPT",1,0,10,TEXT)),List.of(new KnowledgeSample("OCR",0,0,0,TEXT)),List.of(new KnowledgeSample("TRANSCRIPT",0,0,10,"不包含该引文")))){
            var model=model(answer(claim()));assertThatThrownBy(()->new KnowledgeEnricher(model,JSON,false,true).enrichEvidence(new KnowledgeSource("题",null,TEXT,"原摘要","[]"),samples)).isInstanceOf(EnrichmentFailure.class);
        }
        assertThatThrownBy(()->new ClaimContent("字母","I",List.of(),List.of(),"TRANSCRIPT",0,"Ⅰ")).isInstanceOf(IllegalArgumentException.class);
        var invalidInputModel=mock(ChatModel.class);
        assertThatThrownBy(()->new KnowledgeEnricher(invalidInputModel,JSON,false,true).enrich(new KnowledgeSource("题",null,null,"摘要","[]"),List.of(TEXT))).isInstanceOf(EnrichmentFailure.class);
        verifyNoInteractions(invalidInputModel);
    }
    @Test void strictClaimSchemaRejectsUnknownFieldsInventedTimesFractionsDuplicatesAndIndirectEvidence()throws Exception{
        var parser=new KnowledgeEnricher(mock(ChatModel.class),JSON,false,true);
        for(String change:List.of("time","fraction","kind","condition","duplicate")){
            var node=(com.fasterxml.jackson.databind.node.ObjectNode)JSON.readTree(answer(claim()));var c=(com.fasterxml.jackson.databind.node.ObjectNode)node.path("claims").get(0);
            switch(change){case "time"->c.put("startMs",0);case "fraction"->c.put("sourceOrdinal",0.5);case "kind"->c.put("sourceKind","VISUAL_DESCRIPTION");case "condition"->c.putArray("conditions").add("模型推断的条件");case "duplicate"->((com.fasterxml.jackson.databind.node.ArrayNode)node.path("claims")).add(c.deepCopy());}
            assertThatThrownBy(()->parser.parse(node.toString())).isInstanceOf(EnrichmentFailure.class);
        }
    }
    @Test void capsListsAndTextsWithoutInventingConfidenceOrTruthVerdicts(){
        assertThatThrownBy(()->new ClaimContent("t","无依据",List.of(),List.of(),"TRANSCRIPT",0,TEXT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new ClaimContent("t","顺序扫描更合适",Collections.nCopies(5,"当数据量较小时"),List.of(),"TRANSCRIPT",0,TEXT)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new EnrichmentResult.ClaimExtraction(Collections.nCopies(9,claim()))).isInstanceOf(IllegalArgumentException.class);
        assertThat(new EnrichmentResult("摘要",List.of("要点"),List.of(EnrichmentResult.Category.LEARNING)).claimExtraction()).isNull();
    }
}

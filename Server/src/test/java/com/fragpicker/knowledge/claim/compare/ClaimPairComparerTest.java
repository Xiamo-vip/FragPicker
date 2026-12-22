package com.fragpicker.knowledge.claim.compare;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.knowledge.claim.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class ClaimPairComparerTest {
    private final ObjectMapper json=new ObjectMapper();private final ClaimPairComparer parser=new ClaimPairComparer(json);
    private ClaimContent words(){return new ClaimContent("检索策略","可以顺序扫描",List.of("小表"),List.of(),"TRANSCRIPT",0,"小表可以顺序扫描。");}
    private CompareInput input(){return new CompareInput(List.of(10L,20L),List.of(new CompareInput.Snapshot(100,10,1,words(),0,1000,"a".repeat(64),"甲","甲作者"),new CompareInput.Snapshot(200,20,1,words(),0,1000,"b".repeat(64),"乙","乙作者")));}
    private String answer(ClaimComparison.Kind kind)throws Exception{return json.writeValueAsString(Map.of("assessments",List.of(new ClaimPairComparer.Assessment(100,200,kind,"对比两侧条件，属于模型候选而非事实裁决。",words().quote(),words().quote()))));}
    @Test void requestContainsOnlySelectedGroupedEvidenceAndNoToolsOrIdentityFields()throws Exception{
        var request=parser.request(input());assertThat(request.toolSpecifications()).isNullOrEmpty();assertThat(request.messages()).hasSize(2);
        String body=((dev.langchain4j.data.message.UserMessage)request.messages().getLast()).singleText();assertThat(body).doesNotContain("videoId","userId","sourceHash","甲作者");assertThat(json.readTree(body).path("claims")).hasSize(2);
    }
    @Test void acceptsAllFiveModelLabelsButDoesNotClaimSemanticAccuracy()throws Exception{for(var kind:ClaimComparison.Kind.values())assertThat(parser.parse(answer(kind),input()).getFirst().kind()).isEqualTo(kind);}
    @Test void emptyValidResponseIsDistinctFromMissingOrGenericAnswer(){assertThat(parser.parse("{\"assessments\":[]}",input())).isEmpty();for(String value:List.of("{}","[]","资料不足","{\"assessments\":[],\"confidence\":1}"))assertThatThrownBy(()->parser.parse(value,input())).isInstanceOf(IllegalArgumentException.class);}
    @Test void rejectsFabricatedIdsQuotesFractionsKindsAndExtraFields()throws Exception{
        for(String mode:List.of("id","quote","fraction","kind","extra")){var root=json.readTree(answer(ClaimComparison.Kind.AGREEMENT));var item=(com.fasterxml.jackson.databind.node.ObjectNode)root.path("assessments").get(0);
            switch(mode){case "id"->item.put("claimB",300);case "quote"->item.put("quoteA","模型自创依据");case "fraction"->item.put("claimA",100.5);case "kind"->item.put("kind","AUTHOR_WRONG");case "extra"->item.put("startMs",0);}
            assertThatThrownBy(()->parser.parse(root.toString(),input())).isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test void rejectsSameVideoPairsReverseOrderAndDuplicatePairs()throws Exception{
        var in=input();var three=new CompareInput(in.videoIds(),List.of(in.claims().get(0),new CompareInput.Snapshot(150,10,1,words(),0,1000,"a".repeat(64),"甲",null),in.claims().get(1)));
        var root=json.readTree(answer(ClaimComparison.Kind.AGREEMENT));((com.fasterxml.jackson.databind.node.ObjectNode)root.path("assessments").get(0)).put("claimB",150);assertThatThrownBy(()->parser.parse(root.toString(),three)).isInstanceOf(IllegalArgumentException.class);
        var duplicate=json.readTree(answer(ClaimComparison.Kind.AGREEMENT));((com.fasterxml.jackson.databind.node.ArrayNode)duplicate.path("assessments")).add(duplicate.path("assessments").get(0).deepCopy());assertThatThrownBy(()->parser.parse(duplicate.toString(),in)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new ClaimPairComparer.Assessment(200,100,ClaimComparison.Kind.AGREEMENT,"说明","小表","小表")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void strictJsonRejectsDuplicateKeysTrailingDataAndOverBoundResponse(){for(String text:List.of("{\"assessments\":[],\"assessments\":[]}","{\"assessments\":[]} {}","x".repeat(32769)))assertThatThrownBy(()->parser.parse(text,input())).isInstanceOf(IllegalArgumentException.class);}
    @Test void incompleteSelectionCannotGenerateARequest(){var in=new CompareInput(List.of(10L,20L),List.of(input().claims().getFirst()));assertThat(in.ready()).isFalse();assertThatThrownBy(()->parser.request(in)).isInstanceOf(IllegalArgumentException.class);}
    @Test void unicodeLiteralAndCollectionCapsDoNotInventAConfidenceCertificate(){assertThatThrownBy(()->new CompareInput(List.of(20L,10L),input().claims())).isInstanceOf(IllegalArgumentException.class);assertThatThrownBy(()->new ClaimPairComparer.Assessment(100,200,ClaimComparison.Kind.AGREEMENT,"x".repeat(601),"小表","小表")).isInstanceOf(IllegalArgumentException.class);assertThat(input().toString()).doesNotContain(words().quote());}
}

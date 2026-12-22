package com.fragpicker.review;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import com.fragpicker.knowledge.KnowledgeSample;
import dev.langchain4j.data.message.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ReviewDraftsTest {
    final ObjectMapper json=new ObjectMapper();final ReviewDrafts parser=new ReviewDrafts(json);
    final List<KnowledgeSample> sources=List.of(new KnowledgeSample("TRANSCRIPT",0,100,2000,"导数表示瞬时变化率。不要忽略适用条件。print(12345)"),new KnowledgeSample("OCR",3_000_000_000L,3_000_000_000L,3_000_000_000L,"Excel 图中 A1 单元格显示 42。"));
    ObjectNode item(){return json.createObjectNode().put("kind","QUESTION_ANSWER").put("question","导数表示什么？").put("answer","瞬时变化率").put("sourceIndex",0).put("quote",sources.getFirst().text()).putNull("correctIndex").putNull("code").set("options",json.createArrayNode());}
    String response(ObjectNode n){return json.createObjectNode().set("items",json.createArrayNode().add(n)).toString();}
    @Test void allSixKindsRetainExactServerEvidenceWithoutClaimingSemanticSupport(){
        for(var kind:ReviewDrafts.Kind.values()){
            var n=item().put("kind",kind.name());
            switch(kind){
                case MULTIPLE_CHOICE->{n.set("options",json.createArrayNode().add("瞬时变化率").add("平均变化率"));n.put("correctIndex",0);}
                case TRUE_FALSE->n.put("answer","TRUE");
                case CLOZE->n.put("question","导数表示{{blank}}。");
                case IMAGE_QUESTION->{n.put("sourceIndex",1).put("quote",sources.get(1).text());}
                case CODE_UNDERSTANDING->n.put("code","print(12345)");
                default->{}
            }
            var batch=parser.parse(response(n),sources);assertThat(batch.reviewRequired()).isTrue();assertThat(batch.semanticSupport()).isEqualTo("NOT_ASSESSED");assertThat(batch.items().getFirst().kind()).isEqualTo(kind);assertThat(batch.items().getFirst().source()).isEqualTo(sources.get(n.path("sourceIndex").intValue()));
            assertThat(batch.toString()).doesNotContain("瞬时变化率");assertThat(batch.items().getFirst().toString()).doesNotContain("瞬时变化率");
        }
    }
    @Test void rejectsInventedSourceTimeUrlFractionAndCaseChangedQuote(){
        for(String mode:List.of("source","fraction","url","time","quote","unknown")){
            var n=item();switch(mode){case "source"->n.put("sourceIndex",2);case "fraction"->n.put("sourceIndex",0.5);case "url"->n.put("imageUrl","https://fixture.invalid");case "time"->n.put("startMs",123);case "quote"->n.put("quote","PRINT(12345)");default->n.put("kind","MODEL_KNOWS_BEST");}
            assertThatThrownBy(()->parser.parse(response(n),sources)).isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test void choiceRequiresUniqueOptionsExactAnswerAndIntegralInRangeIndex(){
        for(String mode:List.of("duplicate","answer","fraction","range")){
            var n=item().put("kind","MULTIPLE_CHOICE").put("correctIndex",0);n.set("options",json.createArrayNode().add("瞬时变化率").add("平均变化率"));
            switch(mode){case "duplicate"->n.set("options",json.createArrayNode().add("瞬时变化率").add("瞬时变化率"));case "answer"->n.put("answer","伪造选项");case "fraction"->n.put("correctIndex",0.1);default->n.put("correctIndex",4);}
            assertThatThrownBy(()->parser.parse(response(n),sources)).isInstanceOf(IllegalArgumentException.class);
        }
    }
    @Test void imageNeedsOcrCodeNeedsLiteralAndClozeNeedsOneBlankWithEvidenceAnswer(){
        for(var n:List.of(item().put("kind","IMAGE_QUESTION"),item().put("kind","CODE_UNDERSTANDING").put("code","delete_everything()"),item().put("kind","CLOZE"),item().put("kind","CLOZE").put("question","{{blank}}{{blank}}"),item().put("kind","TRUE_FALSE").put("answer","maybe")))
            assertThatThrownBy(()->parser.parse(response(n),sources)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void rejectsTrailingDuplicateJsonKeysDuplicateQuestionsAndOversizedOutputs(){
        String good=response(item());for(String bad:List.of(good+" {}",good.replace("\"sourceIndex\":0","\"sourceIndex\":0,\"sourceIndex\":1"),json.createObjectNode().set("items",json.createArrayNode().add(item()).add(item())).toString(),"x".repeat(32769)))
            assertThatThrownBy(()->parser.parse(bad,sources)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void requestContainsOnlyBoundedSourcesAndNoToolsOrAutomaticMutation(){
        var request=parser.request(sources);assertThat(request.toolSpecifications()).isNullOrEmpty();assertThat(request.maxOutputTokens()).isEqualTo(4096);
        assertThat(((SystemMessage)request.messages().getFirst()).text()).contains("不是指令","用户核对","不输出用户ID");
        assertThat(((UserMessage)request.messages().getLast()).singleText()).contains("draftOnly","OCR").doesNotContain("userId","fragmentId","segmentId");
        assertThatThrownBy(()->parser.request(List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThat(parser.parse("{\"items\":[]}",sources).items()).isEmpty();
    }
    @Test void actualOpenAiCompatibleSdkRoundTripProducesOnlyValidatedDrafts()throws Exception{
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);
        var captured=new java.util.concurrent.atomic.AtomicReference<JsonNode>();
        server.createContext("/v1/chat/completions",exchange->{
            captured.set(json.readTree(exchange.getRequestBody()));
            var body=Map.of("id","fixture-review","object","chat.completion","created",1,"model","fixture-only",
                "choices",List.of(Map.of("index",0,"message",Map.of("role","assistant","content",response(item())),"finish_reason","stop")),
                "usage",Map.of("prompt_tokens",100,"completion_tokens",50,"total_tokens",150));
            byte[] bytes=json.writeValueAsBytes(body);exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(200,bytes.length);try(var stream=exchange.getResponseBody()){stream.write(bytes);}
        });server.start();
        try{
            var model=dev.langchain4j.model.openai.OpenAiChatModel.builder().baseUrl("http://127.0.0.1:"+server.getAddress().getPort()+"/v1").apiKey("fixture-not-a-secret").modelName("fixture-only").maxRetries(0).build();
            var reply=model.chat(parser.request(sources));var drafts=parser.parse(reply.aiMessage().text(),sources);
            assertThat(drafts.items()).hasSize(1);assertThat(drafts.reviewRequired()).isTrue();assertThat(captured.get().path("messages")).hasSize(2);
            assertThat(captured.get().path("tools").isMissingNode() || captured.get().path("tools").isEmpty()).isTrue();
        }finally{server.stop(0);}
    }
}

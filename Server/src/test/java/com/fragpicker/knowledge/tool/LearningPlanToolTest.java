package com.fragpicker.knowledge.tool;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.search.*;
import com.fragpicker.learning.plan.*;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import java.time.LocalDate;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class LearningPlanToolTest {
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    private final LearningPlanToolReader reader=mock(LearningPlanToolReader.class);
    private final SearchService search=mock(SearchService.class);
    private final HistoryToolFactory factory=new HistoryToolFactory(search,json,mock(com.fragpicker.digest.DigestReadService.class),mock(com.fragpicker.knowledge.similarity.SimilarKnowledgeReader.class),mock(com.fragpicker.knowledge.graph.GraphReadService.class),mock(com.fragpicker.knowledge.claim.SavedClaimComparisonReader.class),reader);
    private HistorySearchTool tool(){return factory.bind(new CurrentUser(9L));}
    private ToolExecutionRequest call(String args){return ToolExecutionRequest.builder().id("plan").name("buildLearningPlan").arguments(args).build();}
    private String input(){return "{\"topicId\":12,\"goal\":\"七天学习 Redis\",\"days\":7,\"dailyMinutes\":20}";}
    private LearningPlanToolReader.Preview result(String goal){
        var request=new LearningPlan.Request(12L,goal,7L,20L,LocalDate.of(2026,12,25),List.of(),List.of());
        var draft=new LearningPlanEngine().build(request,"Redis专题",1,List.of(),List.of(),List.of()).fingerprint("a".repeat(64));return new LearningPlanToolReader.Preview(draft,List.of(),List.of());
    }
    @Test void schemaExposesOnlyDiscoveryAndReadOnlyPlanInputs(){
        var specs=tool().specifications();assertThat(specs).hasSize(11);var spec=specs.stream().filter(s->s.name().equals("buildLearningPlan")).findFirst().orElseThrow();
        assertThat(spec.parameters().properties().keySet()).containsExactlyInAnyOrder("topicQuery","topicId","goal","days","dailyMinutes","startDate","videoIds","requiredConceptIds");
        assertThat(spec.description()).contains("只读","不保存","不能猜ID");assertThat(spec.parameters().properties()).doesNotContainKeys("userId","confirmed","requestKey","sql");
    }
    @Test void strictArgumentsRejectOwnerInjectionDuplicateKeysCoercionAndMutatingFields(){
        for(String args:List.of("{}","[]",input()+" {}",input().replace("12","12.5"),input().replace("12","\"12\""),input().replace("12","9223372036854775808"),input().replace("\"days\":7","\"days\":7,\"days\":8"),input().replace("\"days\":7","\"days\":29"),input().replace("\"dailyMinutes\":20","\"dailyMinutes\":241"),input().replace("\"goal\":\"七天学习 Redis\",",""),input().replace("}",",\"userId\":10}"),input().replace("}",",\"confirmed\":true}"),input().replace("}",",\"videoIds\":[1,1]}"),input().replace("}",",\"videoIds\":[1.2]}"),input().replace("}",",\"videoIds\":\"1\"}"),input().replace("}",",\"startDate\":\"not-date\"}"),"{\"topicQuery\":\"Redis\",\"topicId\":12}")){
            var t=tool();assertThat(t.execute(call(args))).as(args).contains("INVALID_TOOL_ARGUMENTS");assertThat(t.calls()).isOne();assertThat(t.cards()).isEmpty();
        }
        verifyNoInteractions(reader,search);
    }
    @Test void topicDiscoveryIsBoundToOwnerAndDoesNotPretendToHaveChosenTheTopic()throws Exception{
        when(reader.topics(9,"Redis")).thenReturn(new LearningPlanToolReader.Choices(List.of(new LearningPlanToolReader.TopicChoice(12,"Redis专题",3,4)),true));
        var t=tool();var response=json.readTree(t.execute(call("{\"topicQuery\":\"Redis\"}")));assertThat(response.path("status").asText()).isEqualTo("TOPIC_SELECTION_REQUIRED");assertThat(response.path("hasMore").asBoolean()).isTrue();assertThat(response.path("persisted").asBoolean()).isFalse();assertThat(response.path("items").get(0).path("id").asLong()).isEqualTo(12);assertThat(t.cards()).isEmpty();verify(reader,never()).preview(anyLong(),any());
    }
    @Test void returnsNormalizedDraftButNeverCardsPathsOrAnAlreadySavedPlan()throws Exception{
        when(reader.preview(eq(9L),any())).thenReturn(result("七天学习 Redis"));var response=json.readTree(tool().execute(call(input())));
        assertThat(response.path("status").asText()).isEqualTo("DRAFT_ONLY");assertThat(response.path("requiresClientConfirmation").asBoolean()).isTrue();assertThat(response.path("persisted").asBoolean()).isFalse();assertThat(response.path("draft").path("inputFingerprint").asText()).isEqualTo("a".repeat(64));assertThat(response.toString()).doesNotContain("videoMediaPath","planId","requestKey");
        verify(reader).preview(eq(9L),argThat(r->r.topicId()==12 && r.days()==7 && r.dailyMinutes()==20 && r.startDate()==null && r.videoIds().isEmpty()));
    }
    @Test void sharesExistingThreeCallBudgetAndBindingsRemainIsolated(){
        when(reader.preview(anyLong(),any())).thenReturn(result("goal"));var t=tool();for(int i=0;i<3;i++)assertThat(t.execute(call(input()))).contains("DRAFT_ONLY");assertThat(t.execute(call(input()))).contains("TOOL_LIMIT_REACHED");verify(reader,times(3)).preview(eq(9L),any());
        factory.bind(new CurrentUser(10L)).execute(call(input()));verify(reader).preview(eq(10L),any());assertThat(factory.bind(new CurrentUser(11L)).calls()).isZero();
    }
    @Test void knownAndUnexpectedFailuresDoNotLeakPrivateServiceMessages(){
        when(reader.preview(eq(9L),any())).thenThrow(new ApiException(HttpStatus.NOT_FOUND,"TOPIC_UNAVAILABLE","private-secret"));assertThat(tool().execute(call(input()))).contains("TOPIC_UNAVAILABLE").doesNotContain("private-secret");
        when(reader.preview(eq(9L),any())).thenThrow(new IllegalStateException("private-secret"));assertThat(tool().execute(call(input()))).contains("TOOL_UNAVAILABLE").doesNotContain("private-secret");
    }
    private SearchResponse.Hit card(String text){return new SearchResponse.Hit(42,"真实视频",null,LocalDate.of(2026,12,25),"摘要",List.of(),"/private/media","/private/cover",0,0,false,new SearchResponse.Match(3,"TRANSCRIPT",0,0L,2000L,text));}
    @Test void onlyVerifiedReaderCardsAreRegisteredAndNeverSerializedAsMediaPaths(){
        var card=card("Redis证据");var base=result("goal");when(reader.preview(eq(9L),any())).thenReturn(new LearningPlanToolReader.Preview(base.draft(),List.of(new LearningPlanToolReader.Citation("S:1","[资料42#3]","CURRENT_INDEX_MATCH")),List.of(card)));
        var t=tool();assertThat(t.execute(call(input()))).contains("[资料42#3]").doesNotContain("/private/media","/private/cover");assertThat(t.resolve("[资料42#3]")).isEqualTo(card);assertThat(t.resolve("[资料42#99]")).isNull();
    }
    @Test void oversizedOutputRejectsWholeDraftWithoutRegisteringPartialCards(){
        var base=result("x".repeat(48000));when(reader.preview(eq(9L),any())).thenReturn(new LearningPlanToolReader.Preview(base.draft(),List.of(),List.of(card("证据"))));var t=tool();assertThat(t.execute(call(input()))).contains("PLAN_TOOL_OUTPUT_TOO_LARGE");assertThat(t.cards()).isEmpty();
    }
    @Test void ambiguousCitationCannotReplaceEarlierSearchEvidence(){
        when(search.hybridSegments(anyLong(),any(),eq(3))).thenReturn(new SearchResponse(List.of(card("旧依据")),1));var base=result("goal");when(reader.preview(eq(9L),any())).thenReturn(new LearningPlanToolReader.Preview(base.draft(),List.of(),List.of(card("新依据"))));
        var t=tool();t.findKnowledgeSegments("Redis",null,null,null,null,null);assertThat(t.execute(call(input()))).contains("CITATION_AMBIGUOUS");assertThat(t.resolve("[资料42#3]").match().text()).isEqualTo("旧依据");
    }
}

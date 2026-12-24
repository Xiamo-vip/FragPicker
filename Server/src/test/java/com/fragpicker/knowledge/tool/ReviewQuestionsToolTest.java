package com.fragpicker.knowledge.tool;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.review.chat.*;
import com.fragpicker.chat.turn.ChatTurnResult;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static com.fragpicker.review.chat.ChatReviewFixtures.*;

class ReviewQuestionsToolTest {
    final ReviewQuestionsReader reader=mock(ReviewQuestionsReader.class);
    final HistoryToolFactory factory=new HistoryToolFactory(null,JSON,null,null,null,null,null,null,null,null,null,reader);
    HistorySearchTool tool(){return factory.bind(new CurrentUser(9L));}
    ToolExecutionRequest request(String args){return ToolExecutionRequest.builder().name("generateReviewQuestions").arguments(args).build();}
    void ready(){when(reader.read(eq(9L),any())).thenReturn(observation(context()));when(reader.canonical(context(),response())).thenReturn(response());when(reader.parse(context(),response())).thenReturn(batch());when(reader.current(9,context())).thenReturn(true);}
    @Test void schemaIsOnlyEvidenceSelectionAndBoundedDraftPreferences() {
        var spec=tool().specifications().stream().filter(s->s.name().equals(HistorySearchTool.REVIEW_NAME)).findFirst().orElseThrow();
        assertThat(spec.parameters().properties().keySet()).containsExactlyInAnyOrder("segmentId","fragmentId","startMs","endMs","maxQuestions","kinds");
        assertThat(spec.description()).contains("只读","不创建卡片","用户需在客户端","不额外调用模型");
    }
    @Test void strictArgumentsRejectOwnerWritesMixedRangesDuplicatesAndWrongTypes() {
        for(String args:List.of("{}","[]","null","{\"userId\":9}","{\"segmentId\":1,\"confirmed\":true}",
            "{\"segmentId\":1,\"fragmentId\":42}","{\"fragmentId\":42,\"startMs\":0,\"endMs\":0}",
            "{\"fragmentId\":42,\"startMs\":0.5,\"endMs\":5000}","{\"segmentId\":\"1\"}","{\"segmentId\":1,\"segmentId\":2}",
            "{\"segmentId\":1,\"maxQuestions\":6}","{\"segmentId\":1,\"kinds\":[]}","{\"segmentId\":1,\"kinds\":[null]}",
            "{\"segmentId\":1,\"kinds\":[\"BAD\"]}","{\"segmentId\":1,\"kinds\":[\"CLOZE\",\"CLOZE\"]}","{\"segmentId\":1} {}")) {
            var t=tool();assertThat(t.execute(request(args))).as(args).contains("INVALID_TOOL_ARGUMENTS");assertThat(t.calls()).isOne();
        }
        verifyNoInteractions(reader);
    }
    @Test void zeroStartAndOwnedRangeAreForwardedWithoutModelUser()throws Exception {
        ready();var t=tool();String raw=t.execute(request("{\"fragmentId\":42,\"startMs\":0,\"endMs\":5000,\"maxQuestions\":2,\"kinds\":[\"QUESTION_ANSWER\"]}"));
        assertThat(raw).contains("TRANSCRIPT","NOT_ASSESSED").doesNotContain("\"owner\"","\"userId\"","fingerprint");
        verify(reader).read(9,new ReviewQuestions.Request(null,42L,0L,5000L,2L,List.of("QUESTION_ANSWER")));
        assertThat(JSON.readTree(raw).path("cardWritesPerformed").asBoolean()).isFalse();assertThat(t.cards()).isEmpty();
    }
    @Test void validatedQuestionsProduceInternalPayloadAndServerSummaryNotRawModelProse()throws Exception {
        ready();var t=tool();t.execute(request("{\"segmentId\":11}"));String answer=t.finalizeAnswer(response());
        assertThat(answer).contains("1道","尚未保存").doesNotContain("导数","[资料");
        assertThat(t.reviewQuestionsPayload()).isEqualTo(new ReviewQuestions.Payload(context(),response()));t.ensureReviewQuestionsCurrent();verify(reader).current(9,context());
        String legacy=JSON.writeValueAsString(new ChatTurnResult(answer,List.of(),false,2,1,t.reviewQuestionsPayload()));
        assertThat(legacy).doesNotContain("responseJson","fingerprint","\"owner\"","sourceHash");
    }
    @Test void structuralModeDoesNotExistBeforeSuccessfulSourceRead() {
        var t=tool();assertThat(t.structuredAnswerInstructions()).isNull();assertThat(t.reviewQuestionsPayload()).isNull();
        assertThat(t.execute(request("{\"segmentId\":1}"))).contains("TOOL_UNAVAILABLE");
        assertThat(t.structuredAnswerInstructions()).isNull();assertThatCode(t::ensureReviewQuestionsCurrent).doesNotThrowAnyException();
    }
    @Test void structuredInstructionsAreAddedOnlyForReadContext() {
        ready();when(reader.instructions(context())).thenReturn("CHAT_REVIEW_QUESTIONS_V1 JSON");var t=tool();t.execute(request("{\"segmentId\":11}"));
        assertThat(t.structuredAnswerInstructions()).contains("CHAT_REVIEW_QUESTIONS_V1");
        assertThat(t.getPeriodicReport("WEEK",null,true)).contains("CHAT_STRUCTURE_CONFLICT");
    }
    @Test void invalidDraftIsNotAcceptedOrExposedAsACompletedQuestion() {
        ready();when(reader.canonical(context(),"bad")).thenThrow(new IllegalArgumentException("private-evidence"));var t=tool();t.execute(request("{\"segmentId\":11}"));
        assertThatThrownBy(()->t.finalizeAnswer("bad")).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_REVIEW_DRAFT_INVALID")).hasMessageNotContaining("private-evidence");
        assertThat(t.reviewQuestionsPayload()).isNull();
    }
    @Test void changedSourceAbortsWithSanitizedConflict() {
        ready();var t=tool();t.execute(request("{\"segmentId\":11}"));when(reader.current(9,context())).thenThrow(new IllegalStateException("private-db-path"));
        assertThatThrownBy(t::ensureReviewQuestionsCurrent).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_REVIEW_SOURCE_CHANGED")).hasMessageNotContaining("private-db-path");
    }
    @Test void differentSecondContextLatchesFailureRatherThanMixingEvidence() {
        ready();var c=context();var other=new ReviewQuestions.Context(c.owner(),c.segmentId(),c.segmentRevision(),43,c.startMs(),c.endMs(),c.maxQuestions(),c.kinds(),c.sources(),"b".repeat(64),c.version());
        when(reader.read(eq(9L),any())).thenReturn(observation(c),observation(other));var t=tool();t.execute(request("{\"segmentId\":11}"));
        assertThat(t.execute(request("{\"segmentId\":12}"))).contains("CHAT_REVIEW_CONTEXT_CHANGED");
        assertThatThrownBy(()->t.finalizeAnswer(response())).isInstanceOf(ApiException.class);
    }
    @Test void sharesBudgetAndBindsEachUserOutsideArguments() {
        ready();var t=tool();for(int i=0;i<3;i++)assertThat(t.execute(request("{\"segmentId\":11}"))).contains("CHAT_REVIEW_QUESTIONS_V1");
        assertThat(t.getLearningProgress(null,null)).contains("TOOL_LIMIT_REACHED");verify(reader,times(3)).read(eq(9L),any());
        factory.bind(new CurrentUser(10L)).generateReviewQuestions(11L,null,null,null,null,null);verify(reader).read(eq(10L),any());
        assertThat(factory.bind(new CurrentUser(11L)).calls()).isZero();
    }
}

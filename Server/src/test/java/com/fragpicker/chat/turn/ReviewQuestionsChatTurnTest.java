package com.fragpicker.chat.turn;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.tool.HistoryToolFactory;
import com.fragpicker.review.chat.*;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.StreamingChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static com.fragpicker.review.chat.ChatReviewFixtures.*;

/** Scripted provider protocol test, not an external-model quality claim. */
class ReviewQuestionsChatTurnTest {
    @SuppressWarnings("unchecked")
    ChatTurnEngine engine(ReviewQuestionsReader reader,List<ChatRequest> seen,boolean valid) {
        when(reader.read(eq(9L),any())).thenReturn(observation(context()));when(reader.instructions(context())).thenReturn("CHAT_REVIEW_QUESTIONS_V1 only JSON");
        when(reader.canonical(context(),response())).thenReturn(response());when(reader.parse(context(),response())).thenReturn(batch());when(reader.current(9,context())).thenReturn(valid);
        var model=mock(StreamingChatModel.class);var n=new AtomicInteger();
        doAnswer(inv->{seen.add(inv.getArgument(0));StreamingChatResponseHandler cb=inv.getArgument(1);
            var message=n.getAndIncrement()==0?AiMessage.builder().toolExecutionRequests(List.of(ToolExecutionRequest.builder().id("review").name("generateReviewQuestions")
                .arguments("{\"fragmentId\":42,\"startMs\":0,\"endMs\":5000}").build())).build():AiMessage.from(response());
            cb.onCompleteResponse(ChatResponse.builder().aiMessage(message).build());return null;
        }).when(model).chat(any(ChatRequest.class),any(StreamingChatResponseHandler.class));
        ObjectProvider<StreamingChatModel> provider=mock(ObjectProvider.class);when(provider.getIfAvailable()).thenReturn(model);
        return new ChatTurnEngine(provider,new HistoryToolFactory(null,JSON,null,null,null,null,null,null,null,null,null,reader),new ChatTurnProperties(Duration.ofSeconds(5),1));
    }
    @Test void secondMainModelRoundGeneratesValidatedPendingQuestionsWithoutCardWritesOrFakeCitations() {
        var reader=mock(ReviewQuestionsReader.class);var seen=new ArrayList<ChatRequest>();
        var result=engine(reader,seen,true).stream(new CurrentUser(9L),List.of(),"请根据这一段出题",new TurnCancellation(),new ChatTurnListener(){});
        assertThat(result.modelRounds()).isEqualTo(2);assertThat(result.toolCalls()).isOne();assertThat(result.cards()).isEmpty();
        assertThat(result.answer()).contains("1道","尚未保存");assertThat(result.reviewQuestions().responseJson()).isEqualTo(response());
        assertThat(seen.get(1).messages().getFirst().toString()).contains("CHAT_REVIEW_QUESTIONS_V1");verify(reader).current(9,context());
    }
    @Test void changedEvidencePreventsFinalDraftPublication() {
        var reader=mock(ReviewQuestionsReader.class);var seen=new ArrayList<ChatRequest>();
        assertThatThrownBy(()->engine(reader,seen,false).stream(new CurrentUser(9L),List.of(),"出题",new TurnCancellation(),new ChatTurnListener(){}))
            .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_REVIEW_SOURCE_CHANGED"));
    }
}

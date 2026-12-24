package com.fragpicker.chat.turn;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.tool.HistoryToolFactory;
import com.fragpicker.learning.report.LearningProgressToolReader;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.message.*;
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

/** Scripted provider, real turn engine and dispatch; this is not a paid/live model validation. */
class LearningProgressChatTurnTest {
    @SuppressWarnings("unchecked")
    ChatTurnEngine engine(boolean current,List<ChatRequest> seen,LearningProgressToolReader reader) {
        var proof=new LearningProgressToolReader.Proof("WEEK","2024-01-01","a".repeat(64));
        var view=new LearningProgressToolReader.View(LearningProgressToolReader.VERSION,"CURRENT","WEEK","2024-01-01","2024-01-08",
            "Asia/Shanghai","2024-01-02T00:00:00Z",true,"RETAINED","CURRENT_QUEUE",null,List.of("NOT_MASTERY"),false,false);
        when(reader.read(9,"WEEK",null)).thenReturn(new LearningProgressToolReader.Observation(view,proof));when(reader.current(9,proof)).thenReturn(current);
        var model=mock(StreamingChatModel.class);var round=new AtomicInteger();
        doAnswer(inv->{ChatRequest request=inv.getArgument(0);seen.add(request);StreamingChatResponseHandler cb=inv.getArgument(1);
            var message=round.getAndIncrement()==0?AiMessage.builder().toolExecutionRequests(List.of(ToolExecutionRequest.builder()
                .id("progress").name("getLearningProgress").arguments("{}").build())).build():AiMessage.from("以下仅为保留学习记录，不代表掌握程度。");
            cb.onCompleteResponse(ChatResponse.builder().aiMessage(message).build());return null;
        }).when(model).chat(any(ChatRequest.class),any(StreamingChatResponseHandler.class));
        ObjectProvider<StreamingChatModel> provider=mock(ObjectProvider.class);when(provider.getIfAvailable()).thenReturn(model);
        return new ChatTurnEngine(provider,new HistoryToolFactory(null,new ObjectMapper(),null,null,null,null,null,null,null,null,reader),new ChatTurnProperties(Duration.ofSeconds(5),1));
    }
    @Test void completesTwoRoundOwnerBoundReadAndChecksEvidenceWithoutVideoCards() {
        var reader=mock(LearningProgressToolReader.class);var seen=new ArrayList<ChatRequest>();
        var result=engine(true,seen,reader).stream(new CurrentUser(9L),List.of(),"我本周学习进度如何",new TurnCancellation(),new ChatTurnListener(){});
        assertThat(result.toolCalls()).isOne();assertThat(result.modelRounds()).isEqualTo(2);assertThat(result.cards()).isEmpty();
        assertThat(seen).hasSize(2);assertThat(seen.get(1).messages()).anyMatch(m->m instanceof ToolExecutionResultMessage);
        verify(reader).read(9,"WEEK",null);verify(reader).current(eq(9L),any());
    }
    @Test void changedEvidencePreventsPublishingFinalTurnResult() {
        var reader=mock(LearningProgressToolReader.class);var seen=new ArrayList<ChatRequest>();
        assertThatThrownBy(()->engine(false,seen,reader).stream(new CurrentUser(9L),List.of(),"我的学习进度",new TurnCancellation(),new ChatTurnListener(){}))
            .isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_LEARNING_PROGRESS_CHANGED"));
        assertThat(seen).hasSize(2);
    }
}

package com.fragpicker.knowledge.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.auth.CurrentUser;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ReviewQuestionsContractTest {
    @Test void registersQuestionDraftToolWithoutModelSelectedUserOrConfirmation() {
        var tool=new HistoryToolFactory(null,new ObjectMapper(),null,null,null).bind(new CurrentUser(9L));
        var spec=tool.specifications().stream().filter(s->s.name().equals("generateReviewQuestions")).findFirst();
        assertThat(spec).as("generateReviewQuestions must be registered").isPresent();
        assertThat(spec.orElseThrow().parameters().properties()).doesNotContainKeys("userId","confirmed","requestId","sql");
        assertThat(tool.execute(ToolExecutionRequest.builder().name("generateReviewQuestions").arguments("{\"userId\":10}").build()))
            .contains("INVALID_TOOL_ARGUMENTS").doesNotContain("UNKNOWN_TOOL");
    }
}

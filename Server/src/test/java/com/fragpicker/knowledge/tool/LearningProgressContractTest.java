package com.fragpicker.knowledge.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.auth.CurrentUser;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

/** Same black-box contract runs against both the unmodified and upgraded tool registry. */
class LearningProgressContractTest {
    @Test void exposesOwnerBoundReadOnlyProgressAndRejectsModelSelectedOwner() {
        var tool=new HistoryToolFactory(null,new ObjectMapper(),null,null,null).bind(new CurrentUser(9L));
        var spec=tool.specifications().stream().filter(s->s.name().equals("getLearningProgress")).findFirst();
        assertThat(spec).as("getLearningProgress must be registered").isPresent();
        assertThat(spec.orElseThrow().parameters().properties().keySet()).containsExactlyInAnyOrder("period","date");
        assertThat(tool.execute(ToolExecutionRequest.builder().id("progress").name("getLearningProgress")
            .arguments("{\"userId\":10}").build())).contains("INVALID_TOOL_ARGUMENTS").doesNotContain("UNKNOWN_TOOL");
    }
}

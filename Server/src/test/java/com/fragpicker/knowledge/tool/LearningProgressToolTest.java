package com.fragpicker.knowledge.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.learning.report.LearningProgressToolReader;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class LearningProgressToolTest {
    final ObjectMapper json=new ObjectMapper();
    final LearningProgressToolReader reader=mock(LearningProgressToolReader.class);
    final HistoryToolFactory factory=new HistoryToolFactory(null,json,null,null,null,null,null,null,null,null,reader);
    HistorySearchTool tool(){return factory.bind(new CurrentUser(9L));}
    ToolExecutionRequest call(String args){return ToolExecutionRequest.builder().id("p").name(HistorySearchTool.PROGRESS_NAME).arguments(args).build();}
    LearningProgressToolReader.Observation observation(String fingerprint){
        var view=new LearningProgressToolReader.View(LearningProgressToolReader.VERSION,"CURRENT","WEEK","2024-01-01","2024-01-08",
            "Asia/Shanghai","2024-01-02T00:00:00Z",true,"RETAINED_RECORDS","CURRENT_QUEUE",null,List.of("NOT_MASTERY"),false,false);
        return new LearningProgressToolReader.Observation(view,new LearningProgressToolReader.Proof("WEEK","2024-01-01",fingerprint));
    }
    @Test void schemaHasNoOwnerWriteCommandOrSourceParameters() {
        var spec=tool().specifications().stream().filter(s->s.name().equals(HistorySearchTool.PROGRESS_NAME)).findFirst().orElseThrow();
        assertThat(spec.parameters().properties().keySet()).containsExactlyInAnyOrder("period","date");
        assertThat(spec.parameters().required()).isNullOrEmpty();
        assertThat(spec.description()).contains("只读","不创建卡片","掌握程度","没有视频citation");
    }
    @Test void strictDispatchRejectsOwnerCommandsDuplicatesWrongTypesAndInvalidDates() {
        for(String args:List.of("[]","null","{\"userId\":10}","{\"owner\":10}","{\"cardId\":1}","{\"confirmed\":true}",
            "{\"period\":\"WEEK\",\"period\":\"YEAR\"}","{\"period\":1}","{\"period\":\"week\"}",
            "{\"date\":4}","{\"date\":\"2024-02-30\"}","{\"date\":\"2024-1-01\"}","{} {}")) {
            var t=tool();assertThat(t.execute(call(args))).as(args).contains("INVALID_TOOL_ARGUMENTS");assertThat(t.calls()).isOne();
        }
        verifyNoInteractions(reader);
    }
    @Test void omittedAndNullPeriodDefaultToCurrentWeek() {
        when(reader.read(9,"WEEK",null)).thenReturn(observation("a".repeat(64)));
        assertThat(tool().execute(call("{}"))).contains("CURRENT");
        assertThat(tool().execute(call("{\"period\":null,\"date\":null}"))).contains("CURRENT");
        verify(reader,times(2)).read(9,"WEEK",null);
    }
    @Test void observationsDoNotExposeProofOrGenerateVideoCards()throws Exception {
        when(reader.read(9,"WEEK",null)).thenReturn(observation("a".repeat(64)));var t=tool();
        String raw=t.execute(call("{}"));
        assertThat(raw).doesNotContain("fingerprint","proof","owner","userId","[资料");
        assertThat(json.readTree(raw).path("writesPerformed").asBoolean()).isFalse();assertThat(t.cards()).isEmpty();
    }
    @Test void ownerAndCallBudgetAreBoundPerTurn() {
        when(reader.read(anyLong(),eq("WEEK"),isNull())).thenReturn(observation("a".repeat(64)));var t=tool();
        for(int i=0;i<3;i++)assertThat(t.execute(call("{}"))).contains("CURRENT");
        assertThat(t.getDailyDigest("2024-01-01")).contains("TOOL_LIMIT_REACHED");
        verify(reader,times(3)).read(9,"WEEK",null);
        factory.bind(new CurrentUser(10L)).getLearningProgress(null,null);verify(reader).read(10,"WEEK",null);
        assertThat(factory.bind(new CurrentUser(11L)).calls()).isZero();
    }
    @Test void compatibilityFactoryReturnsUnavailableRatherThanInventingZero() {
        var t=new HistoryToolFactory(null,json,null,null,null).bind(new CurrentUser(9L));
        assertThat(t.getLearningProgress(null,null)).contains("TOOL_UNAVAILABLE").doesNotContain("dueNow");
        assertThatCode(t::ensureLearningProgressCurrent).doesNotThrowAnyException();
    }
    @Test void errorsNeverExposePrivateExceptionText() {
        when(reader.read(9,"WEEK",null)).thenThrow(new ApiException(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","private-key"));
        assertThat(tool().getLearningProgress(null,null)).contains("SESSION_INVALID").doesNotContain("private-key");
        doThrow(new IllegalStateException("private-db-url")).when(reader).read(9,"WEEK",null);
        assertThat(tool().getLearningProgress(null,null)).contains("TOOL_UNAVAILABLE").doesNotContain("private-db-url");
    }
    @Test void failedReadCreatesNoFinalEvidenceCheck() {
        var t=tool();t.getLearningProgress(null,null);t.ensureLearningProgressCurrent();verify(reader,never()).current(anyLong(),any());
    }
    @Test void finalEvidenceCheckUsesBoundOwnerAndDeduplicatesIdenticalSnapshots() {
        var o=observation("a".repeat(64));when(reader.read(9,"WEEK",null)).thenReturn(o);when(reader.current(9,o.proof())).thenReturn(true);
        var t=tool();t.getLearningProgress(null,null);t.getLearningProgress(null,null);t.ensureLearningProgressCurrent();
        verify(reader).current(9,o.proof());assertThat(t.calls()).isEqualTo(2);
    }
    @Test void changedEvidenceAbortsWithSanitizedConflict() {
        var o=observation("a".repeat(64));when(reader.read(9,"WEEK",null)).thenReturn(o);var t=tool();t.getLearningProgress(null,null);
        assertThatThrownBy(t::ensureLearningProgressCurrent).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_LEARNING_PROGRESS_CHANGED"));
        doThrow(new IllegalStateException("private-path")).when(reader).current(9,o.proof());
        assertThatThrownBy(t::ensureLearningProgressCurrent).hasMessageNotContaining("private-path");
    }
    @Test void multipleDifferentSnapshotsLatchAmbiguity() {
        when(reader.read(9,"WEEK",null)).thenReturn(observation("a".repeat(64)),observation("b".repeat(64)));
        var t=tool();assertThat(t.getLearningProgress(null,null)).contains("CURRENT");
        assertThat(t.getLearningProgress(null,null)).contains("LEARNING_PROGRESS_CHANGED");
        assertThatThrownBy(t::ensureLearningProgressCurrent).isInstanceOf(ApiException.class);verify(reader,never()).current(anyLong(),any());
    }
    @Test void finalizationIsNotADispatchableModelTool() {
        assertThat(tool().execute(ToolExecutionRequest.builder().id("x").name("ensureLearningProgressCurrent").arguments("{}").build())).contains("UNKNOWN_TOOL");
        verifyNoInteractions(reader);
    }
    @Test void operationalTraceContainsOnlyFixedStatusPeriodAndSnapshotCount() {
        var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(HistorySearchTool.class);
        var appender=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();logger.addAppender(appender);
        try {
            var o=observation("a".repeat(64));when(reader.read(9,"WEEK",null)).thenReturn(o);when(reader.current(9,o.proof())).thenReturn(true);
            var t=tool();t.getLearningProgress(null,null);t.ensureLearningProgressCurrent();
            assertThat(appender.list).extracting(ch.qos.logback.classic.spi.ILoggingEvent::getFormattedMessage)
                .containsExactly("learning_progress_tool_read period=WEEK status=CURRENT","learning_progress_tool_finalize status=VERIFIED snapshots=1");
            assertThat(appender.list.toString()).doesNotContain("2024","fingerprint","aaaa","userId","CURRENT_QUEUE");
        } finally {logger.detachAppender(appender);appender.stop();}
    }
}

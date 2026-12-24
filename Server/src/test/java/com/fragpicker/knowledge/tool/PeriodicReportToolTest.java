package com.fragpicker.knowledge.tool;

import com.fasterxml.jackson.databind.*;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.search.SearchService;
import com.fragpicker.learning.report.*;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class PeriodicReportToolTest {
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    private final PeriodicReportToolReader reader=mock(PeriodicReportToolReader.class);
    private final SearchService search=mock(SearchService.class);
    private final HistoryToolFactory factory=new HistoryToolFactory(search,json,mock(com.fragpicker.digest.DigestReadService.class),mock(com.fragpicker.knowledge.similarity.SimilarKnowledgeReader.class),mock(com.fragpicker.knowledge.graph.GraphReadService.class),mock(com.fragpicker.knowledge.claim.SavedClaimComparisonReader.class),mock(com.fragpicker.learning.plan.LearningPlanToolReader.class),reader);
    private HistorySearchTool tool(){return factory.bind(new CurrentUser(9L));}
    private ToolExecutionRequest call(String args){return ToolExecutionRequest.builder().id("report").name(HistorySearchTool.REPORT_NAME).arguments(args).build();}
    private PeriodicReportToolReader.Observation observed(PeriodicReportToolReader.Proof proof){
        var view=new PeriodicReportToolReader.View(PeriodicReportToolReader.VERSION,proof==null?"NOT_CREATED":"CURRENT",proof==null?null:"SUCCEEDED","MONTH","2024-01-01","2024-02-01","Asia/Shanghai",proof==null?null:proof.reportId(),proof==null?null:proof.revision(),proof==null?null:"2024-02-01T00:00:00Z",proof==null?null:false,"RETAINED_RECORDS_AT_READ_TIME_NOT_LIFETIME_TOTALS",null,List.of("NO_SEMANTIC_VALIDATION"),false,false);
        return new PeriodicReportToolReader.Observation(view,proof);
    }
    private PeriodicReportToolReader.Proof proof(){return new PeriodicReportToolReader.Proof(12,3,"a".repeat(64));}
    @Test void schemaExposesOnlyReadOnlyPeriodAndDate(){var specs=tool().specifications();assertThat(specs).hasSize(10);var spec=specs.stream().filter(s->s.name().equals(HistorySearchTool.REPORT_NAME)).findFirst().orElseThrow();assertThat(spec.parameters().properties().keySet()).containsExactlyInAnyOrder("period","date","structured");assertThat(spec.parameters().required()).containsExactly("period");assertThat(spec.description()).contains("只读","不会创建","复习和自报实践不是观看时长或掌握度","没有视频citation");}
    @Test void strictArgumentsRejectOwnerIdsCommandsDuplicateKeysWrongTypesAndInvalidDates(){for(String s:List.of("{}","[]","null","{\"period\":\"MONTH\",\"userId\":10}","{\"period\":\"MONTH\",\"reportId\":12}","{\"period\":\"MONTH\",\"confirmed\":true}","{\"period\":\"MONTH\",\"period\":\"YEAR\"}","{\"period\":1}","{\"period\":null}","{\"period\":\"month\"}","{\"period\":\"MONTH\",\"date\":2}","{\"period\":\"MONTH\",\"date\":\"2024-02-30\"}","{\"period\":\"MONTH\",\"date\":\" 2024-01-01\"}","{\"period\":\"MONTH\",\"date\":\"2024-1-01\"}","{\"period\":\"MONTH\"} {}")){var t=tool();assertThat(t.execute(call(s))).as(s).contains("INVALID_TOOL_ARGUMENTS");assertThat(t.calls()).isOne();}verifyNoInteractions(reader,search);}
    @Test void unknownNamesCannotInvokeReaderOrFinalizationMethod(){assertThat(tool().execute(ToolExecutionRequest.builder().id("x").name("ensureReportsCurrent").arguments("{}").build())).contains("UNKNOWN_TOOL");verifyNoInteractions(reader);}
    @Test void dateOmittedOrNullIsPassedToOwnerBoundServerClock(){when(reader.read(9,"WEEK",null)).thenReturn(observed(null));assertThat(tool().execute(call("{\"period\":\"WEEK\"}"))).contains("NOT_CREATED");assertThat(tool().execute(call("{\"period\":\"WEEK\",\"date\":null}"))).contains("NOT_CREATED");verify(reader,times(2)).read(9,"WEEK",null);}
    @Test void currentResponseDoesNotSerializeProofCreateVideoCardsOrExposeOwner()throws Exception{when(reader.read(9,"MONTH","2024-01-01")).thenReturn(observed(proof()));var t=tool();var raw=t.execute(call("{\"period\":\"MONTH\",\"date\":\"2024-01-01\"}"));var n=json.readTree(raw);assertThat(n.path("status").asText()).isEqualTo("CURRENT");assertThat(n.path("startDate").asText()).isEqualTo("2024-01-01");assertThat(raw).doesNotContain("fingerprint","proof","owner","userId","[资料");assertThat(t.cards()).isEmpty();assertThat(n.path("writesPerformed").asBoolean()).isFalse();verify(reader,never()).current(anyLong(),any());}
    @Test void sharesThreeCallLimitAcrossToolsAndSeparatesOwners(){when(reader.read(anyLong(),eq("MONTH"),isNull())).thenReturn(observed(null));var t=tool();for(int i=0;i<3;i++)assertThat(t.execute(call("{\"period\":\"MONTH\"}"))).contains("NOT_CREATED");assertThat(t.getDailyDigest("2024-01-01")).contains("TOOL_LIMIT_REACHED");verify(reader,times(3)).read(9,"MONTH",null);factory.bind(new CurrentUser(10L)).getPeriodicReport("MONTH",null);verify(reader).read(10,"MONTH",null);assertThat(factory.bind(new CurrentUser(11L)).calls()).isZero();}
    @Test void knownAndUnexpectedErrorsNeverLeakPrivateExceptionText(){when(reader.read(9,"MONTH",null)).thenThrow(new ApiException(HttpStatus.UNAUTHORIZED,"SESSION_INVALID","secret"));assertThat(tool().getPeriodicReport("MONTH",null)).contains("SESSION_INVALID").doesNotContain("secret");doThrow(new IllegalStateException("private-db-path")).when(reader).read(9,"MONTH",null);assertThat(tool().getPeriodicReport("MONTH",null)).contains("TOOL_UNAVAILABLE").doesNotContain("private-db-path");}
    @Test void oldCompatibilityFactoryLeavesOtherToolsWorkingAndReportUnavailable(){var old=new HistoryToolFactory(search,json,null,null,null);var t=old.bind(new CurrentUser(9L));assertThat(t.getPeriodicReport("MONTH",null)).contains("TOOL_UNAVAILABLE");assertThatCode(t::ensureReportsCurrent).doesNotThrowAnyException();}
    @Test void finalizationRechecksOnlySuccessfullyObservedReportsWithBoundOwner(){var p=proof();when(reader.read(9,"MONTH",null)).thenReturn(observed(p));when(reader.current(9,p)).thenReturn(true);var t=tool();t.getPeriodicReport("MONTH",null);t.ensureReportsCurrent();verify(reader).current(9,p);assertThat(t.calls()).isOne();}
    @Test void unchangedRepeatedObservationIsRecheckedOnce(){var p=proof();when(reader.read(9,"MONTH",null)).thenReturn(observed(p));when(reader.current(9,p)).thenReturn(true);var t=tool();t.getPeriodicReport("MONTH",null);t.getPeriodicReport("MONTH",null);t.ensureReportsCurrent();verify(reader).current(9,p);}
    @Test void changedOrUnavailableFinalEvidenceFailsWithSanitizedConflict(){var p=proof();when(reader.read(9,"MONTH",null)).thenReturn(observed(p));var t=tool();t.getPeriodicReport("MONTH",null);assertThatThrownBy(t::ensureReportsCurrent).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("CHAT_REPORT_CHANGED"));when(reader.current(9,p)).thenThrow(new IllegalStateException("private-secret"));assertThatThrownBy(t::ensureReportsCurrent).hasMessageNotContaining("private-secret");}
    @Test void differentVersionsOfSameReportLatchAmbiguityInsteadOfMixingFacts(){when(reader.read(9,"MONTH",null)).thenReturn(observed(proof()),observed(new PeriodicReportToolReader.Proof(12,4,"b".repeat(64))));var t=tool();assertThat(t.getPeriodicReport("MONTH",null)).contains("CURRENT");assertThat(t.getPeriodicReport("MONTH",null)).contains("REPORT_EVIDENCE_CHANGED");assertThatThrownBy(t::ensureReportsCurrent).isInstanceOf(ApiException.class);verify(reader,never()).current(anyLong(),any());}
    @Test void noCurrentEvidenceDoesNotAddFinalQueriesOrFalseProof(){when(reader.read(9,"MONTH",null)).thenReturn(observed(null));var t=tool();t.getPeriodicReport("MONTH",null);t.ensureReportsCurrent();verify(reader,never()).current(anyLong(),any());}
    @Test void logsRedactViewObservationAndProof(){assertThat(observed(proof()).toString()).doesNotContain("2024","12","fingerprint");assertThat(proof().toString()).doesNotContain("aaaa","12");assertThat(observed(proof()).view().toString()).doesNotContain("2024");}
}

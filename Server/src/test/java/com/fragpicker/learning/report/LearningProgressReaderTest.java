package com.fragpicker.learning.report;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class LearningProgressReaderTest {
    final GrowthFactsService facts=mock(GrowthFactsService.class);
    final LearningProgressMapper data=mock(LearningProgressMapper.class);
    final LearningProgressToolReader reader=new LearningProgressToolReader(facts,data,new ObjectMapper().findAndRegisterModules());
    GrowthFactsService.Facts facts(Instant at) {
        return new GrowthFactsService.Facts(GrowthFactsService.VERSION,"MONTH",LocalDate.of(2024,1,1),LocalDate.of(2024,2,1),
            "Asia/Shanghai",at,false,"RETAINED_RECORDS_AT_READ_TIME_NOT_LIFETIME_TOTALS",
            new GrowthFactsService.Counts(2,3,2,0,4,1,1,new GrowthFactsService.Ratings(1,1,1,1),2,1,1,2,1),
            new GrowthFactsService.Ratio(1,2,new BigDecimal("50"),"NOT_VIEWS"),
            new GrowthFactsService.Ratio(0,2,BigDecimal.ZERO,"NOT_SEMANTIC_DUPLICATION"),List.of(),List.of(),
            List.of(new GrowthFactsService.Unavailable("KNOWLEDGE_MASTERY","NOT_ASSESSED")));
    }
    void stub(){when(facts.get(eq(9L),eq("MONTH"),any())).thenReturn(facts(Instant.parse("2024-02-01T00:00:00Z")));
        when(data.queue(eq(9L),any())).thenReturn(new LearningProgressMapper.Queue(4,3,2,1,1));}
    @Test void projectsBoundedAggregatesWithSeparateCurrentQueueAndNoPrivateIds()throws Exception {
        stub();var result=reader.read(9,"MONTH","2024-01-12");
        assertThat(result.view().data().periodActivity().reviewEvents()).isEqualTo(4);
        assertThat(result.view().data().currentReviewQueue().dueNow()).isEqualTo(3);
        assertThat(result.view().queueScope()).contains("NOT_HISTORICAL_PERIOD_QUEUE");
        assertThat(result.view().writesPerformed()).isFalse();assertThat(result.view().modelInvoked()).isFalse();
        var encoded=new ObjectMapper().writeValueAsString(result.view());
        assertThat(encoded).doesNotContain("fingerprint","userId","fragmentId","cardId","question","answer");
        verify(facts).get(9,"MONTH",LocalDate.of(2024,1,12));
        verify(data).queue(9,LocalDateTime.of(2024,2,1,0,0));
    }
    @Test void unchangedCountsRemainCurrentAsReadClockAdvances() {
        stub();var proof=reader.read(9,"MONTH","2024-01-12").proof();
        when(facts.get(9,"MONTH",LocalDate.of(2024,1,1))).thenReturn(facts(Instant.parse("2024-02-01T01:00:00Z")));
        assertThat(reader.current(9,proof)).isTrue();
    }
    @Test void changedQueueInvalidatesFinalEvidence() {
        stub();var proof=reader.read(9,"MONTH","2024-01-12").proof();
        when(data.queue(eq(9L),any())).thenReturn(new LearningProgressMapper.Queue(4,4,2,2,0));
        assertThat(reader.current(9,proof)).isFalse();
    }
    @Test void invalidOwnerOrCalendarCannotReadData() {
        assertThatThrownBy(()->reader.read(0,"MONTH",null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->reader.read(9,"DAY",null)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->reader.read(9,"MONTH","2024-02-30")).isInstanceOf(DateTimeException.class);
        verifyNoInteractions(facts,data);
    }
    @Test void queueInvariantsRejectNegativeAndInconsistentCounts() {
        assertThatThrownBy(()->new LearningProgressMapper.Queue(-1,0,0,0,0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->new LearningProgressMapper.Queue(3,2,0,1,2)).isInstanceOf(IllegalArgumentException.class);
        assertThat(new LearningProgressMapper.Queue(0,0,0,0,0).dueNow()).isZero();
    }
    @Test void diagnosticStringsRedactDatesCountsAndProof() {
        stub();var o=reader.read(9,"MONTH","2024-01-12");
        assertThat(o.toString()+o.proof()+o.view()+o.view().data()).doesNotContain("2024","fingerprint",o.proof().fingerprint());
    }
}

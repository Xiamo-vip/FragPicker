package com.fragpicker.review.chat;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.segment.*;
import com.fragpicker.review.*;
import com.fragpicker.user.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;
import static com.fragpicker.review.chat.ChatReviewFixtures.*;

class ReviewQuestionsReaderTest {
    final UserAccountMapper users=mock(UserAccountMapper.class);final SegmentMapper segments=mock(SegmentMapper.class);
    final ReviewQuestionsRangeMapper ranges=mock(ReviewQuestionsRangeMapper.class);final ReviewDraftSourceMapper data=mock(ReviewDraftSourceMapper.class);
    final ReviewQuestionsReader reader=new ReviewQuestionsReader(users,segments,ranges,data,JSON);
    void ready(){var u=new UserAccount();u.setEnabled(true);when(users.selectById(9L)).thenReturn(u);when(ranges.duration(9,42)).thenReturn(5000L);when(data.current(9,42,0,5000)).thenReturn(List.of(source()));}
    ReviewQuestions.Request range(){return new ReviewQuestions.Request(null,42L,0L,5000L,null,null);}
    @Test void rangeDoesNotCreateSegmentAndRemainsRangeAfterUnrelatedSaves() {
        ready();var o=reader.read(9,range());assertThat(o.context().segmentId()).isNull();assertThat(o.context().owner()).isEqualTo(9);
        assertThat(o.view().confirmationRequired()).isTrue();assertThat(o.view().modelInvoked()).isFalse();assertThat(reader.current(9,o.context())).isTrue();verifyNoInteractions(segments);
    }
    @Test void savedSegmentRevisionAndActualSourceHashArePartOfContext() {
        ready();when(segments.get(9,11)).thenReturn(new SegmentService.Saved(11,42,0,5000,"note",1,"title"));
        var request=new ReviewQuestions.Request(11L,null,null,null,null,null);var first=reader.read(9,request).context();
        when(segments.get(9,11)).thenReturn(new SegmentService.Saved(11,42,0,5000,"edited",2,"title"));assertThat(reader.current(9,first)).isFalse();
        var before=reader.read(9,range()).context();var s=source();when(data.current(9,42,0,5000)).thenReturn(List.of(new ReviewDraftSourceMapper.Source(s.sourceKind(),s.sourceOrdinal(),s.startMs(),s.endMs(),s.text(),"b".repeat(64),false)));
        assertThat(reader.current(9,before)).isFalse();
    }
    @Test void boundsAndKnownDurationAreRequiredWithoutGuessingOwnership() {
        ready();assertThatThrownBy(()->reader.read(9,new ReviewQuestions.Request(null,42L,0L,5001L,null,null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->reader.read(9,new ReviewQuestions.Request(11L,42L,null,null,null,null))).isInstanceOf(IllegalArgumentException.class);
        when(ranges.duration(9,42)).thenReturn(null);assertThatThrownBy(()->reader.read(9,range())).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("REVIEW_VIDEO_UNAVAILABLE"));
    }
    @Test void noEvidenceIsExplicitAndDisabledAccountCannotUseAnotherOwnersData() {
        ready();when(data.current(9,42,0,5000)).thenReturn(List.of());assertThatThrownBy(()->reader.read(9,range())).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("REVIEW_EVIDENCE_UNAVAILABLE"));
        assertThatThrownBy(()->reader.read(10,range())).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("SESSION_INVALID"));
    }
    @Test void grammarCountKindAndVerbatimQuoteAreAllChecked() {
        ready();var c=reader.read(9,new ReviewQuestions.Request(null,42L,0L,5000L,1L,List.of("QUESTION_ANSWER"))).context();
        assertThat(reader.parse(c,response()).items()).hasSize(1);
        assertThatThrownBy(()->reader.parse(c,response().replace("\"quote\":\"导数表示变化率。\"","\"quote\":\"无关文字\""))).isInstanceOf(IllegalArgumentException.class);
        var other=reader.read(9,new ReviewQuestions.Request(null,42L,0L,5000L,null,List.of("CLOZE"))).context();
        assertThatThrownBy(()->reader.parse(other,response())).isInstanceOf(IllegalArgumentException.class);
        assertThat(reader.instructions(c)).contains("CHAT_REVIEW_QUESTIONS_V1","不自报正确率或掌握度","最多1题");
    }
    @Test void unsupportedDraftProtocolCannotBeReinterpretedByCurrentParser() {
        ready();var c=reader.read(9,range()).context();
        var old=new ReviewQuestions.Context(c.owner(),c.segmentId(),c.segmentRevision(),c.fragmentId(),c.startMs(),c.endMs(),c.maxQuestions(),c.kinds(),c.sources(),c.fingerprint(),c.version(),"UNSUPPORTED");
        assertThat(reader.current(9,old)).isFalse();assertThatThrownBy(()->reader.parse(old,response())).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void crossOwnerAndDiagnosticStringsDoNotExposeSourceOrOwner() {
        ready();var o=reader.read(9,range());assertThat(reader.current(10,o.context())).isFalse();
        assertThat(o.toString()+o.context()+o.view()).doesNotContain(TEXT,"fingerprint","42");
    }
}

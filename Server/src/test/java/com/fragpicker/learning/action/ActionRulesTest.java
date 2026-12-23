package com.fragpicker.learning.action;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.segment.*;
import com.fragpicker.review.ReviewDraftSourceMapper;
import com.fragpicker.user.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
import static com.fragpicker.learning.action.ActionRules.*;

class ActionRulesTest {
    private final ObjectMapper json=new ObjectMapper().findAndRegisterModules();
    @Test void titleUsesCodePointsNotUtf16UnitsAndNeverSilentlyTruncates(){
        assertThat(text("  做一次实验  ",200,true)).isEqualTo("做一次实验");assertThat(text("🌟".repeat(200),200,true)).hasSize(400);
        for(String s:List.of("", "\u200B\u00A0", "x\nname", "\uD800", "🌟".repeat(201)))assertThatThrownBy(()->text(s,200,true)).isInstanceOf(ApiException.class);
    }
    @Test void notesAllowLineBreaksButRejectHiddenControlsAndBrokenUnicode(){
        assertThat(text(" 第一行\n第二行\t步骤 ",4000,false)).isEqualTo("第一行\n第二行\t步骤");assertThat(text(null,2000,false)).isEmpty();
        for(String s:List.of("\u0000", "x\u0008y", "\uDC00", "x".repeat(4001)))assertThatThrownBy(()->text(s,4000,false)).isInstanceOf(ApiException.class);
        assertThat(meaningful("\u200B\u00A0")).isFalse();assertThat(meaningful("实践结果")).isTrue();
    }
    @Test void datesIdsVersionsKeysAndSourceHashesAreExplicitlyBounded(){
        assertThat(date(null)).isNull();assertThat(date(LocalDate.of(1000,1,1))).isNotNull();assertThat(date(LocalDate.of(9999,12,31))).isNotNull();
        for(LocalDate d:List.of(LocalDate.MIN,LocalDate.MAX,LocalDate.of(999,12,31)))assertThatThrownBy(()->date(d)).isInstanceOf(ApiException.class);
        String id=UUID.randomUUID().toString();assertThat(key(id)).isEqualTo(id);for(String s:List.of("", "1-1-1-1-1","AAAAAAAA-AAAA-4AAA-8AAA-AAAAAAAAAAAA"))assertThatThrownBy(()->key(s)).isInstanceOf(ApiException.class);
        assertThat(fingerprint("a".repeat(64))).hasSize(64);assertThatThrownBy(()->fingerprint("A".repeat(64))).isInstanceOf(ApiException.class);assertThatThrownBy(()->positive(0L)).isInstanceOf(ApiException.class);
        assertThatThrownBy(()->confirmed(false)).isInstanceOf(ApiException.class);assertThatThrownBy(()->status("MASTERED")).isInstanceOf(ApiException.class);
    }
    @Test void dtoRejectsCoercedNumbersAndBooleansBeforeBusinessLogic(){
        for(String input:List.of("{\"segmentId\":1.5}","{\"segmentId\":\"1\"}","{\"segmentId\":9223372036854775808}"))assertThatThrownBy(()->json.readValue(input,ActionCommands.Preview.class)).isInstanceOf(Exception.class);
        for(String input:List.of("{\"confirmed\":\"true\"}","{\"confirmed\":1}","{\"completed\":\"false\"}"))assertThatThrownBy(()->json.readValue(input,ActionCommands.Completion.class)).isInstanceOf(Exception.class);
    }
    private ActionSourceService sourceService(SegmentMapper segments,ReviewDraftSourceMapper evidence){
        var users=mock(UserAccountMapper.class);var u=new UserAccount();u.setEnabled(true);when(users.selectById(9L)).thenReturn(u);return new ActionSourceService(segments,evidence,users,json);
    }
    private SegmentService.Saved segment(long revision){return new SegmentService.Saved(1,2,0,10000,"private-user-note",revision,"真实视频","USER");}
    private ReviewDraftSourceMapper.Source row(String kind,int n){long t=kind.equals("OCR")?n:0;return new ReviewDraftSourceMapper.Source(kind,n,t,kind.equals("OCR")?t:1000,"依据"+n,"a".repeat(64),false);}
    @Test void sourcePreviewSamplesThreeOfEachKindWithoutTreatingNotesAsVideoEvidence()throws Exception{
        var segments=mock(SegmentMapper.class);var evidence=mock(ReviewDraftSourceMapper.class);when(segments.get(9,1)).thenReturn(segment(1));var rows=new ArrayList<ReviewDraftSourceMapper.Source>();for(int i=0;i<6;i++){rows.add(row("TRANSCRIPT",i));rows.add(row("OCR",i));}when(evidence.current(9,2,0,10000)).thenReturn(rows);
        var preview=sourceService(segments,evidence).preview(9,1);assertThat(preview.sources()).hasSize(6);assertThat(preview.sources().stream().filter(s->s.sourceKind().equals("OCR"))).hasSize(3);assertThat(preview.semanticSupport()).isEqualTo("NOT_ASSESSED");assertThat(json.writeValueAsString(preview)).doesNotContain("private-user-note","userId","owner","objectKey");
    }
    @Test void invalidSourcesAreExcludedAndEmptyEvidenceRemainsExplicitlyInsufficient(){
        var segments=mock(SegmentMapper.class);var evidence=mock(ReviewDraftSourceMapper.class);when(segments.get(9,1)).thenReturn(segment(1));when(evidence.current(9,2,0,10000)).thenReturn(List.of(new ReviewDraftSourceMapper.Source("TRANSCRIPT",0,0,1000,"bad\u0000speech","a".repeat(64),false)));
        var p=sourceService(segments,evidence).preview(9,1);assertThat(p.evidenceStatus()).isEqualTo("INSUFFICIENT");assertThat(p.invalidExcluded()).isOne();assertThat(p.sources()).isEmpty();assertThat(p.confirmationRequired()).isTrue();
    }
    @Test void fingerprintDetectsSourceChangesOutsideTheVisibleWindowAndSegmentRevision(){
        var segments=mock(SegmentMapper.class);var evidence=mock(ReviewDraftSourceMapper.class);when(segments.get(9,1)).thenReturn(segment(1));when(evidence.current(9,2,0,10000)).thenReturn(List.of(row("TRANSCRIPT",0)));var service=sourceService(segments,evidence);var a=service.preview(9,1);
        when(evidence.current(9,2,0,10000)).thenReturn(List.of(new ReviewDraftSourceMapper.Source("TRANSCRIPT",0,0,1000,"依据0","b".repeat(64),true)));var b=service.preview(9,1);assertThat(b.inputFingerprint()).isNotEqualTo(a.inputFingerprint());when(segments.get(9,1)).thenReturn(segment(2));assertThat(service.preview(9,1).inputFingerprint()).isNotEqualTo(b.inputFingerprint());
    }
    @Test void unavailableAndDisabledUsersCannotReadSourceContentOrSelectAnotherOwner(){
        var segments=mock(SegmentMapper.class);var evidence=mock(ReviewDraftSourceMapper.class);var service=sourceService(segments,evidence);assertThatThrownBy(()->service.preview(10,1)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("SESSION_INVALID"));assertThatThrownBy(()->service.preview(9,1)).isInstanceOfSatisfying(ApiException.class,e->assertThat(e.code()).isEqualTo("ACTION_SOURCE_UNAVAILABLE"));verifyNoInteractions(evidence);
    }
    @Test void commandAndReturnedSourceLoggingDoesNotExposePrivatePracticeText(){
        var c=new ActionCommands.Create(UUID.randomUUID().toString(),1L,"a".repeat(64),"private-title","private-description",null,true);
        var edit=new ActionCommands.Edit(UUID.randomUUID().toString(),1L,"private-title","private-description",null,"private-result",true);
        assertThat(c.toString()+edit.toString()+new ActionCommands.Completion(UUID.randomUUID().toString(),1L,true,"private-result",true)).doesNotContain("private-");
    }
    @Test void aListCrossingMidnightUsesTheSameBusinessDateForFilteringAndDisplayedOverdueFlags(){
        var time=new java.util.concurrent.atomic.AtomicReference<>(Instant.parse("2026-12-25T15:59:59.999Z"));
        Clock clock=new Clock(){public ZoneId getZone(){return ZoneOffset.UTC;}public Clock withZone(ZoneId zone){return Clock.fixed(time.get(),zone);}public Instant instant(){return time.get();}};
        var mapper=mock(ActionMapper.class);var source=mock(ActionSourceService.class);var users=mock(UserAccountMapper.class);var at=LocalDateTime.parse("2026-12-25T15:59:59");
        var row=new ActionMapper.Row(1,2,3,"a".repeat(64),"b".repeat(64),1L,"任务","",LocalDate.of(2026,12,25),"OPEN","","USER_CREATED",1,null,null,at,at,null,null,null);
        when(mapper.pageActions(9,null,null,null,null,false,LocalDate.of(2026,12,25),null,21)).thenAnswer(i->{time.set(Instant.parse("2026-12-25T16:00:00Z"));return List.of(row);});
        var page=new ActionService(mapper,source,users,clock).page(9,null,null,null,null,false,null,20);
        assertThat(page.items()).singleElement().satisfies(item->assertThat(item.overdue()).isFalse());
    }
}

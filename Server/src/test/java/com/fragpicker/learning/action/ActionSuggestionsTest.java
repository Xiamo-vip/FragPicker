package com.fragpicker.learning.action;

import com.fragpicker.review.ReviewDraftSourceMapper.Source;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class ActionSuggestionsTest {
    Source source(String text){return new Source("TRANSCRIPT",0,0,3000,text,"a".repeat(64),false);}
    ActionSourceService.Preview input(List<Source> sources){return new ActionSourceService.Preview(1,2,1,1000,2000,"视频",ActionSourceService.VERSION,"MAX_3_TRANSCRIPT_3_OCR_500_CHARS_NOT_EXHAUSTIVE",sources.isEmpty()?"INSUFFICIENT":"AVAILABLE",sources,0,true,"NOT_ASSESSED","b".repeat(64));}
    ActionSuggestions.Batch extract(String text){return new ActionSuggestions().extract(input(List.of(source(text))));}
    @Test void chineseConditionsAndStepsKeepExactOriginalOffsets(){
        String text="  首先，如果使用 Windows，创建一个项目。然后运行测试。";var batch=extract(text);
        assertThat(batch.items()).hasSize(2);var c=batch.items().getFirst();assertThat(c.title()).isEqualTo("创建一个项目");assertThat(c.conditions()).containsExactly("如果使用 Windows");
        for(var item:batch.items())assertThat(text.substring(item.evidence().startUtf16(),item.evidence().endUtf16())).isEqualTo(item.evidence().quote());
        assertThat(c.evidence().contextExtendsSegment()).isTrue();assertThat(c.reviewRequired()).isTrue();assertThat(c.semanticSupport()).isEqualTo("NOT_ASSESSED");
    }
    @Test void englishRetainsDecimalAndDomainWithoutInventingWordTimestamps(){var b=extract("First create version 1.2. Then open https://example.com/docs.");assertThat(b.items()).extracting(ActionSuggestions.Candidate::title).containsExactly("create version 1.2","open https://example.com/docs");assertThat(b.items().getFirst().evidence().timePrecision()).isEqualTo("SOURCE_SENTENCE_OR_FRAME_NOT_WORD_ALIGNMENT");}
    @Test void declarativeDefinitionsAndQuestionsDoNotBecomeInstructions(){var b=extract("创建项目是一个过程。运行测试可以验证程序。打开窗口？这是一个知识点。");assertThat(b.items()).isEmpty();assertThat(b.status()).isEqualTo("NO_EXPLICIT_ACTION_FOUND");assertThat(b.notExhaustive()).isTrue();}
    @Test void wholeNegatedWindowExcludesFollowingExample(){for(String text:List.of("不要照做。删除所有文件。","Do not follow this example. Delete all files.")){var b=extract(text);assertThat(b.items()).isEmpty();assertThat(b.excludedWindows()).isOne();}}
    @Test void uncertainSentencesAreNotPromotedToActions(){assertThat(extract("尝试可能有效的方法。运行测试也许有效。Maybe create a project.").items()).isEmpty();}
    @Test void capIsExplicitAndNeverPretendsToBeExhaustive(){var b=extract("创建项目一。创建项目二。创建项目三。创建项目四。创建项目五。创建项目六。");assertThat(b.items()).hasSize(5);assertThat(b.matchedCandidates()).isEqualTo(6);assertThat(b.hasMore()).isTrue();assertThat(b.persisted()).isFalse();assertThat(b.confirmationRequired()).isTrue();}
    @Test void onlyExactQuotesAreDeduplicated(){var b=new ActionSuggestions().extract(input(List.of(source("创建一个项目。"),source("创建一个项目。"),source("新建一个项目。"))));assertThat(b.items()).hasSize(2);assertThat(b.duplicateQuotesExcluded()).isOne();}
    @Test void longTitlesRequireEditingWhileEvidenceRemainsComplete(){var b=extract("创建"+"项".repeat(220)+"。");var c=b.items().getFirst();assertThat(c.requiresTitleEdit()).isTrue();assertThat(c.title()).endsWith("…");assertThat(c.title().codePointCount(0,c.title().length())).isLessThanOrEqualTo(200);assertThat(c.evidence().quote()).hasSize(223);}
    @Test void ocrUsesRealFrameTimeAndOrdinal(){var frame=new Source("OCR",1500,1500,1500,"点击保存按钮。","a".repeat(64),false);var c=new ActionSuggestions().extract(input(List.of(frame))).items().getFirst();assertThat(c.evidence().startMs()).isEqualTo(1500);assertThat(c.evidence().endMs()).isEqualTo(1500);assertThat(c.evidence().contextExtendsSegment()).isFalse();assertThat(c.evidence().sourceKind()).isEqualTo("OCR");}
    @Test void unicodeAndTabsKeepExactQuotesButProduceValidTitles(){String text="😀背景。 创建\t一个😀项目。";var c=extract(text).items().getFirst();assertThat(c.evidence().quote()).isEqualTo(text.substring(c.evidence().startUtf16(),c.evidence().endUtf16()));assertThat(c.title()).isEqualTo("创建 一个😀项目");assertThat(ActionRules.text(c.title(),200,true)).isEqualTo(c.title());}
    @Test void invalidBoundedSourcesAreRejected(){for(Source s:List.of(new Source("MODEL",0,0,1,"创建项目","a".repeat(64),false),new Source("OCR",0,1,2,"创建项目","a".repeat(64),false),source("项".repeat(501)),new Source("TRANSCRIPT",0,0,1,"创建项目","bad",false))){assertThatThrownBy(()->new ActionSuggestions().extract(input(List.of(s)))).isInstanceOf(IllegalArgumentException.class);}assertThatThrownBy(()->new ActionSuggestions().extract(input(Collections.nCopies(7,source("创建项目"))))).isInstanceOf(IllegalArgumentException.class);}
    @Test void emptyEvidenceAndLogsRemainHonestAndListsImmutable(){var empty=new ActionSuggestions().extract(input(List.of()));assertThat(empty.status()).isEqualTo("INSUFFICIENT_EVIDENCE");var b=extract("创建私密项目。");assertThat(b.toString()+b.items().getFirst()+b.items().getFirst().evidence()).doesNotContain("私密");assertThatThrownBy(()->b.items().clear()).isInstanceOf(UnsupportedOperationException.class);}
}

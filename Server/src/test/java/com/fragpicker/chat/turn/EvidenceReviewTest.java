package com.fragpicker.chat.turn;

import com.fragpicker.knowledge.search.SearchResponse;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import static com.fragpicker.chat.turn.EvidenceReview.Status.*;
import static org.assertj.core.api.Assertions.assertThat;

class EvidenceReviewTest {
    private SearchResponse.Hit card(int chunk, String kind, String text) {
        return new SearchResponse.Hit(42, "视频", null, LocalDate.of(2026, 1, 1), "", List.of(),
                null, null, .9, .9, true, new SearchResponse.Match(chunk, kind, 0, 0L, 2000L, text));
    }

    private EvidenceReview.Status assess(String claim, String text) {
        return EvidenceReview.inspect(claim + "[资料42#0]", List.of(card(0, "TRANSCRIPT", text)))
                .checks().getFirst().status();
    }

    @Test void distinguishesDirectPartialOppositeAndUnrelatedWithoutGuessing() {
        assertThat(assess("**系统支持离线检索**。", "系统支持离线检索。下一句。")).isEqualTo(SUPPORTED);
        assertThat(assess("系统支持离线检索，并且无需下载", "系统支持离线检索。")).isEqualTo(PARTIALLY_SUPPORTED);
        assertThat(assess("系统支持离线检索", "系统不支持离线检索。")).isEqualTo(CONFLICTING);
        assertThat(assess("系统不支持离线检索", "系统支持离线检索。")).isEqualTo(CONFLICTING);
        assertThat(assess("系统支持离线检索", "下载后系统支持离线检索。")).isEqualTo(INSUFFICIENT);
        assertThat(assess("系统支持离线检索", "系统支持离线检索？")).isEqualTo(INSUFFICIENT);
        assertThat(assess("系统支持离线检索", "学习微积分。")).isEqualTo(INSUFFICIENT);
        assertThat(assess("延迟为1.5秒", "延迟为11.5秒")).isEqualTo(INSUFFICIENT);
        assertThat(assess("延迟为1.5秒", "延迟为1.5秒")).isEqualTo(SUPPORTED);
    }

    @Test void keepsSeparateEvidenceJudgmentsForAdjacentReferences() {
        var a = card(3, "TRANSCRIPT", "系统支持离线检索。");
        var b = card(7, "OCR", "系统不支持离线检索。");
        var review = EvidenceReview.inspect("前言。系统支持离线检索[资料42#7] [资料42#3]。系统不支持离线检索[资料42#7]", List.of(a, b));
        assertThat(review.checks()).extracting(EvidenceReview.Check::status).containsExactly(CONFLICTING, SUPPORTED, SUPPORTED);
        assertThat(review.checks()).extracting(EvidenceReview.Check::cardIndex).containsExactly(1, 0, 1);
        assertThat(review.toString()).doesNotContain("离线检索");
    }

    @Test void neverPromotesMissingAmbiguousOrIndirectEvidenceAndBoundsWork() {
        String answer = "导数表示瞬时变化率[资料42]";
        var a = card(3, "TITLE", "导数表示瞬时变化率");
        assertThat(EvidenceReview.inspect(answer, List.of(a)).checks().getFirst().reason()).isEqualTo("INDIRECT_SOURCE");
        assertThat(EvidenceReview.inspect(answer, List.of()).checks().getFirst().reason()).isEqualTo("SOURCE_MISSING");
        assertThat(EvidenceReview.inspect(answer, List.of(a, card(4, "TRANSCRIPT", "导数表示瞬时变化率")))
                .checks().getFirst().reason()).isEqualTo("AMBIGUOUS_SOURCE");
        assertThat(EvidenceReview.inspect("一般回答", List.of()).checks()).isEmpty();
        var bounded = EvidenceReview.inspect(answer.repeat(100), List.of(a));
        assertThat(bounded.truncated()).isTrue();
        assertThat(bounded.checks()).hasSize(32);
    }
}

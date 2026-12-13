package com.fragpicker.knowledge.index;

import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class IndexFormatTest {
    @Test void preservesCompleteUnicodeTextWithOverlapAndOriginalSentenceTime() {
        String source = "学😀".repeat(450) + "最后一个知识点"; var chunks = new ArrayList<TextChunk>();
        new UnicodeChunker().append(new IndexSource("TRANSCRIPT", 130, 1000L, 9000L, source), chunks, 100);
        assertThat(chunks).hasSize(3); StringBuilder rebuilt = new StringBuilder(chunks.getFirst().content());
        for (int i = 0; i < chunks.size(); i++) {
            var text = chunks.get(i); assertThat(text.content().codePointCount(0, text.content().length())).isLessThanOrEqualTo(384);
            assertThat(text.startMs()).isEqualTo(1000L); assertThat(text.endMs()).isEqualTo(9000L); assertThat(text.sourceOrdinal()).isEqualTo(130);
            if (i > 0) {
                String previous = chunks.get(i - 1).content(); String overlap = previous.substring(previous.offsetByCodePoints(previous.length(), -48));
                assertThat(text.content()).startsWith(overlap); rebuilt.append(text.content().substring(text.content().offsetByCodePoints(0, 48)));
            }
        }
        assertThat(rebuilt.toString()).isEqualTo(source);
    }
    @Test void prefersSentenceEndsAndStartsOverlapOnAnEarlierBoundary() {
        var chunks = new ArrayList<TextChunk>();
        String lead = "甲".repeat(260) + "。";
        String sentence = "😀".repeat(60) + "！";
        String tail = "乙".repeat(40) + "，" + "丙".repeat(120);
        new UnicodeChunker().append(new IndexSource("TRANSCRIPT", 3, 150L, 8000L,
                lead + sentence + tail), chunks, 10);
        assertThat(chunks).extracting(TextChunk::content).containsExactly(lead + sentence, sentence + tail);
        assertThat(chunks).allSatisfy(c -> {
            assertThat(c.startMs()).isEqualTo(150);
            assertThat(c.endMs()).isEqualTo(8000);
            assertThat(c.sourceOrdinal()).isEqualTo(3);
        });
    }

    @Test void keepsOcrCodeLinesAndPointTimestampAndAvoidsDecimalBoundaries() {
        var chunks = new ArrayList<TextChunk>();
        String line = "x".repeat(270) + "\r\n";
        new UnicodeChunker().append(new IndexSource("OCR", 0, 0L, 0L,
                line + "print('a, b; c!'); ".repeat(10)), chunks, 10);
        assertThat(chunks.getFirst().content()).isEqualTo(line);
        assertThat(chunks).allMatch(c -> c.startMs() == 0 && c.endMs() == 0);
        chunks.clear();
        String text = "学".repeat(270) + "3.14" + "习".repeat(150);
        new UnicodeChunker().append(new IndexSource("SUMMARY", null, null, null, text), chunks, 10);
        assertThat(chunks.getFirst().content()).hasSize(384);
    }

    @Test void everyWindowAdvancesWithBoundedOverlapAcrossManyMultilingualSplits() {
        String source = java.util.stream.IntStream.range(0, 120).mapToObj(i ->
                "😀".repeat(65) + "。第" + i + "段。Hello world! 中文，123.45\n").collect(java.util.stream.Collectors.joining());
        var chunks = new ArrayList<TextChunk>();
        new UnicodeChunker().append(new IndexSource("SUMMARY", null, null, null, source), chunks, 100);
        int end = 0;
        for (var chunk : chunks) {
            String part = chunk.content();
            int start = end == 0 ? 0 : source.indexOf(part, source.offsetByCodePoints(end, -96));
            assertThat(start).isNotNegative();
            if (end != 0) assertThat(source.codePointCount(start, end)).isBetween(48, 96);
            assertThat(part.codePointCount(0, part.length())).isLessThanOrEqualTo(384);
            assertThat(start + part.length()).isGreaterThan(end);
            end = start + part.length();
        }
        assertThat(end).isEqualTo(source.length());
    }

    @Test void boundsChunksExplicitlyAndRejectsInvalidAttribution() {
        var chunker = new UnicodeChunker(); var chunks = new ArrayList<TextChunk>();
        chunker.append(new IndexSource("SUMMARY", null, null, null, " \n"), chunks, 16); assertThat(chunks).isEmpty();
        assertThatThrownBy(() -> chunker.append(new IndexSource("SUMMARY", null, null, null, "学".repeat(10000)), chunks, 16))
                .isInstanceOf(IndexFailure.class).satisfies(e -> { assertThat(((IndexFailure) e).code()).isEqualTo("INDEX_TOO_LARGE"); assertThat(((IndexFailure) e).retryable()).isFalse(); });
        assertThatThrownBy(() -> new TextChunk("TRANSCRIPT", 0, null, null, "原文")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TextChunk("SUMMARY", null, 1L, 2L, "摘要")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TextChunk("TRANSCRIPT", 0, 2L, 1L, "原文")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TextChunk("UNKNOWN", null, null, null, "正文")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void encodesFixedLittleEndianNormalizedVectorsAndDefendsAgainstMutation() {
        float[] unit = new float[512]; unit[0] = 1; byte[] bytes = VectorCodec.encode(unit);
        assertThat(bytes).hasSize(2048); assertThat(Arrays.copyOf(bytes, 4)).containsExactly((byte) 0, (byte) 0, (byte) 128, (byte) 63);
        assertThat(VectorCodec.decode(bytes)).containsExactly(unit);
        var saved = new IndexedChunk(new TextChunk("NOTE", null, null, null, "学习资料"), bytes);
        Arrays.fill(bytes, (byte) 0); byte[] exposed = saved.embedding(); Arrays.fill(exposed, (byte) 0);
        assertThat(VectorCodec.decode(saved.embedding())[0]).isEqualTo(1); assertThat(saved.toString()).doesNotContain("学习资料");
        assertThatThrownBy(() -> VectorCodec.decode(new byte[2047])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VectorCodec.decode(new byte[2048])).isInstanceOf(IllegalArgumentException.class);
        unit[0] = Float.NaN; assertThatThrownBy(() -> VectorCodec.encode(unit)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> VectorCodec.encode(new float[511])).isInstanceOf(IllegalArgumentException.class);
    }
}

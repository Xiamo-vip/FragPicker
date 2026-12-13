package com.fragpicker.knowledge.index;

import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import java.util.*;

/** Source-aware Unicode windows; all nonblank source text is covered, including supplementary characters. */
public class UnicodeChunker {
    public static final String LEGACY_VERSION = "unicode384-overlap48-v1";
    public static final String VERSION = "boundary384-overlap48-96-v2";
    private static final int SIZE = LocalEmbeddingService.MAX_DOCUMENT_CODEPOINTS, OVERLAP = 48;
    public void append(IndexSource source, List<TextChunk> target, int maxChunks) {
        if (source.content() == null || !searchable(source.content())) return;
        String text = source.content(); int from = 0, remaining = text.codePointCount(0, text.length());
        while (from < text.length()) {
            int to = text.offsetByCodePoints(from, Math.min(SIZE, remaining));
            boolean screen = "OCR".equals(source.kind());
            if (to < text.length()) to = boundary(text, text.offsetByCodePoints(from, 256), to, screen);
            String part = text.substring(from, to);
            if (searchable(part)) {
                if (target.size() >= maxChunks) throw new IndexFailure("INDEX_TOO_LARGE", false);
                target.add(new TextChunk(source.kind(), source.sourceOrdinal(), source.startMs(), source.endMs(), part));
            }
            if (to == text.length()) break;
            int next = boundary(text, text.offsetByCodePoints(to, -2 * OVERLAP),
                    text.offsetByCodePoints(to, -OVERLAP), screen);
            remaining -= text.codePointCount(from, next);
            from = next;
        }
    }
    // Choose the latest strongest break in a bounded suffix. Never cross a source row
    // (e.g. a new ASR sentence, key point or OCR frame) or fabricate sub-sentence times.
    private static int boundary(String text, int lower, int upper, boolean screen) {
        int best = upper, priority = 0;
        for (int pos = upper; pos >= lower; ) {
            int cp = text.codePointBefore(pos);
            int next = text.codePointAt(pos);
            int rank = switch (cp) {
                case '\n', '\u2028', '\u2029' -> 4;
                case '\r' -> next == '\n' ? 0 : 4;
                case '。', '！', '？', '!', '?' -> screen ? 0 : 3;
                case '.' -> !screen && Character.isWhitespace(next) ? 3 : 0;
                case '；', ';', '，', '、' -> screen ? 0 : 2;
                case ',' -> !screen && Character.isWhitespace(next) ? 2 : 0;
                default -> Character.isWhitespace(cp) && !screen ? 1 : 0;
            };
            if (rank > priority) {
                priority = rank;
                best = pos;
                if (priority == 4) break;
            }
            pos -= Character.charCount(cp);
        }
        return best;
    }
    private boolean searchable(String text) {
        return text.codePoints().anyMatch(cp -> !Character.isWhitespace(cp) && !Character.isSpaceChar(cp)
                && !Character.isISOControl(cp) && Character.getType(cp) != Character.FORMAT
                && Character.getType(cp) != Character.NON_SPACING_MARK && Character.getType(cp) != Character.ENCLOSING_MARK);
    }
}

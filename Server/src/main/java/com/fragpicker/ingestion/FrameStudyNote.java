package com.fragpicker.ingestion;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** On-demand study material derived exclusively from source excerpts, never from a caption. */
public record FrameStudyNote(List<Cue> cues, List<Snippet> snippets) {
    public record Cue(long atMs, String sourceKind, int ordinal, long startMs, long endMs,
                      String text, boolean truncated) {
        @Override public String toString() { return "Cue[" + sourceKind + ":" + ordinal + "]"; }
    }

    public record Snippet(String kind, int line, String text) {
        @Override public String toString() { return "Snippet[" + kind + ":" + line + "]"; }
    }

    private static final Pattern FORMULA = Pattern.compile(
            "^=\\s*(?:[\\p{L}_][\\p{L}\\d_.]*\\s*\\(|\\$?[A-Za-z]{1,3}\\$?\\d+\\b)");
    private static final Pattern CODE = Pattern.compile(
            "^(?:(?:public|private|protected|class|interface|def|import|package|return|const|let|function|val|var)\\s+"
            + "|(?:print|console\\.log|System\\.out\\.println|if|for|while)\\s*\\(|#include\\s*[<\"]"
            + "|(?:SELECT|INSERT INTO|UPDATE|CREATE TABLE)\\s+.+(?:\\sFROM\\s|\\sSET\\s|\\sVALUES\\s*\\(|\\())",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern ACTION = Pattern.compile(
            "^(?:(?:步骤\\s*)?\\d{1,3}[.、:：)）]\\s*|第[一二三四五六七八九十\\d]+步[：:]?\\s*)?"
            + "(?:点击|双击|右键|选中|选择|拖动|按下|输入|打开|勾选|切换到|插入|另存为|保存为).+");

    static FrameStudyNote extract(String ocr, List<Cue> cues) {
        var snippets = new ArrayList<Snippet>();
        if (ocr != null) {
            int line = 0;
            var lines = ocr.lines().iterator();
            while (lines.hasNext() && snippets.size() < 6) {
                String raw = lines.next();
                line++;
                if (raw.length() > 512 || raw.isBlank()) continue;
                String value = raw.strip();
                String kind = FORMULA.matcher(value).find() ? "FORMULA"
                        : CODE.matcher(value).find() ? "CODE"
                        : ACTION.matcher(value).matches() ? "ACTION" : null;
                if (kind != null) snippets.add(new Snippet(kind, line, raw));
            }
        }
        return cues.isEmpty() && snippets.isEmpty() ? null : new FrameStudyNote(List.copyOf(cues), List.copyOf(snippets));
    }
}

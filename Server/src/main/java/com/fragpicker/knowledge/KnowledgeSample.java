package com.fragpicker.knowledge;

/** Bounded, owned direct evidence. Times describe the source, never a generated claim. */
public record KnowledgeSample(String sourceKind, long sourceOrdinal, long startMs, long endMs, String text) {
    public KnowledgeSample {
        if (!("TRANSCRIPT".equals(sourceKind) || "OCR".equals(sourceKind)) || sourceOrdinal < 0
                || startMs < 0 || endMs < startMs || "OCR".equals(sourceKind) && startMs != endMs
                || text == null || text.isBlank() || text.codePointCount(0, text.length()) > 500)
            throw new IllegalArgumentException("Invalid direct evidence sample");
    }
    @Override public String toString() { return "KnowledgeSample[content=REDACTED]"; }
}

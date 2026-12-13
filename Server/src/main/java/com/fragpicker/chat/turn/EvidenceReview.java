package com.fragpicker.chat.turn;

import com.fragpicker.knowledge.search.SearchResponse;
import java.util.*;
import java.util.regex.Pattern;

/** Local, extractive checks over immutable answer snapshots, not a truth or confidence score. */
public record EvidenceReview(String method, List<Check> checks, boolean truncated) {
    public enum Status { SUPPORTED, PARTIALLY_SUPPORTED, CONFLICTING, INSUFFICIENT }
    public record Check(String claim, String marker, Integer cardIndex, Status status, String reason) {
        @Override public String toString() { return "Check[" + status + "]"; }
    }

    static final Pattern CITATION = Pattern.compile("\\[资料[1-9][0-9]{0,18}(?:#(?:0|[1-9][0-9]{0,9}))?]");
    private static final Pattern SENTENCE = Pattern.compile("[。！？!?；;\\r\\n]+|\\.(?=\\s|$)");
    private static final Pattern PART = Pattern.compile("，并且|,并且|，同时|；|并且|而且");
    private static final Pattern OPPOSITE = Pattern.compile("不支持|支持|不允许|允许|不可以|可以|不需要|需要");
    private static final int LIMIT = 32;

    public static EvidenceReview inspect(String answer, List<SearchResponse.Hit> cards) {
        if (answer == null) return new EvidenceReview("EXTRACTIVE_V1", List.of(), false);
        var lookup = new HashMap<String, Integer>();
        for (int i = 0; i < cards.size(); i++) {
            var card = cards.get(i);
            String prefix = "[资料" + card.fragmentId();
            lookup.put(prefix + "#" + card.match().chunkOrdinal() + "]", i);
            // A legacy video-only marker must never guess between two snapshots.
            lookup.merge(prefix + "]", i, (a, b) -> -1);
        }
        var out = new ArrayList<Check>();
        var matcher = CITATION.matcher(answer);
        int last = 0;
        String claim = "";
        while (matcher.find()) {
            if (out.size() == LIMIT) return new EvidenceReview("EXTRACTIVE_V1", List.copyOf(out), true);
            String before = answer.substring(last, matcher.start());
            if (!before.isBlank()) claim = preceding(before);
            last = matcher.end();
            String marker = matcher.group();
            Integer index = lookup.get(marker);
            if (index == null || index < 0) {
                out.add(new Check(claim, marker, null, Status.INSUFFICIENT,
                        index == null ? "SOURCE_MISSING" : "AMBIGUOUS_SOURCE"));
            } else {
                var match = cards.get(index).match();
                Status status = assess(claim, match);
                String reason = switch (status) {
                    case SUPPORTED -> "EXACT_SENTENCE";
                    case PARTIALLY_SUPPORTED -> "EXACT_PART";
                    case CONFLICTING -> "OPPOSITE_WORDING";
                    case INSUFFICIENT -> claim.isBlank() ? "NO_CLEAR_CLAIM" :
                            direct(match) ? "NO_DIRECT_MATCH" : "INDIRECT_SOURCE";
                };
                out.add(new Check(claim, marker, index, status, reason));
            }
        }
        return new EvidenceReview("EXTRACTIVE_V1", List.copyOf(out), false);
    }

    private static String preceding(String before) {
        String line = before.strip();
        if (line.endsWith("?") || line.endsWith("？")) return "";
        String[] sentences = SENTENCE.split(line);
        if (sentences.length == 0) return "";
        String text = sentences[sentences.length - 1].strip().replaceFirst("^(?:[-*+] |#{1,6} |\\d+[.、] )", "");
        if (text.length() > 512) return "";
        if (text.startsWith("**") && text.endsWith("**") && text.length() > 4)
            text = text.substring(2, text.length() - 2);
        return text.strip();
    }

    private static boolean direct(SearchResponse.Match m) {
        return "TRANSCRIPT".equals(m.sourceKind()) || "OCR".equals(m.sourceKind());
    }

    private static Status assess(String claim, SearchResponse.Match m) {
        if (m.text() != null && (m.text().contains("？") || m.text().contains("?"))) return Status.INSUFFICIENT;
        if (!direct(m) || m.text() == null || claim.codePoints().filter(Character::isLetterOrDigit).count() < 4)
            return Status.INSUFFICIENT;
        boolean exact = false, partial = false;
        String opposite = flip(claim);
        var parts = PART.split(claim);
        // Keep digits, operators, units, qualifiers and case; never accept a substring as a full sentence.
        for (String sentence : SENTENCE.split(m.text())) {
            String source = sentence.strip();
            if (source.isEmpty()) continue;
            if (source.equals(opposite)) return Status.CONFLICTING;
            if (source.equals(claim)) exact = true;
            if (parts.length > 1 && source.codePoints().filter(Character::isLetterOrDigit).count() >= 4) {
                for (String part : parts) if (part.strip().equals(source)) partial = true;
            }
        }
        return exact ? Status.SUPPORTED : partial ? Status.PARTIALLY_SUPPORTED : Status.INSUFFICIENT;
    }

    private static String flip(String claim) {
        var match = OPPOSITE.matcher(claim);
        if (!match.find()) return null;
        String verb = match.group();
        int start = match.start(), end = match.end();
        if (match.find() || end == claim.length()) return null;
        String prefix = claim.substring(0, start);
        if (prefix.contains("不") || prefix.contains("未") || prefix.contains("无") || prefix.contains("没")) return null;
        return prefix + (verb.startsWith("不") ? verb.substring(1) : "不" + verb) + claim.substring(end);
    }
}

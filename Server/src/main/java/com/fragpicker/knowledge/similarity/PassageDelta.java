package com.fragpicker.knowledge.similarity;

import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;

/** Directional, extractive hints, never proof of novelty or contradiction. */
public record PassageDelta(Kind kind, String quote) {
    public enum Kind { EXAMPLE, CONDITION, VALUE, POLARITY, DETAIL }

    private static final Pattern BOUNDARY = Pattern.compile("[。！？!?；;\\r\\n]+|\\.(?=\\s|$)|(?<=[，,])(?=比如|例如|举例|如果|仅当|只有)");
    private static final Pattern CASE = Pattern.compile("例如|比如|举例|案例[：:]|以.{1,24}为例|for example\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONDITION = Pattern.compile("如果|仅当|只要|只有|除非|前提是|适用于|当.{1,32}时|在.{1,32}情况下|\\b(?:if|unless|only when)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBER = Pattern.compile("[+-]?\\d+(?:\\.\\d+)?%?");
    private static final Pattern NEGATION = Pattern.compile("不(?=支持|允许|需要|可以|应该|建议|适用|能)|禁止|无需|不能|不可|\\bnot\\b");
    private static final Pattern SPACE = Pattern.compile("\\s+");
    private static final Pattern TRAILING = Pattern.compile("[，,]+$");

    private static String key(String text) {
        return SPACE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC).strip()).replaceAll(" ");
    }

    static Set<String> known(List<ContentComparison.Chunk> chunks) {
        var seen = new HashSet<String>();
        for (var chunk : chunks)
            for (String part : BOUNDARY.split(chunk.content()))
                seen.add(key(TRAILING.matcher(part.strip()).replaceAll("")));
        return seen;
    }

    static List<PassageDelta> extract(String current, String reference, Set<String> known, boolean similar) {
        var previous = key(reference);
        var values = NUMBER.matcher(previous).results().map(m -> m.group()).toList();
        var hints = new LinkedHashMap<String, PassageDelta>();
        for (String part : BOUNDARY.split(current)) {
            String quote = TRAILING.matcher(part.strip()).replaceAll("");
            String normalized = key(quote);
            if (known.contains(normalized) || hints.containsKey(normalized)
                    || normalized.codePoints().filter(Character::isLetterOrDigit).limit(3).count() < 3) continue;
            Kind kind;
            if (CASE.matcher(normalized).find()) kind = Kind.EXAMPLE;
            else if (CONDITION.matcher(normalized).find()) kind = Kind.CONDITION;
            else if (similar && NUMBER.matcher(normalized).results().anyMatch(m -> !values.contains(m.group())))
                kind = Kind.VALUE;
            else if (similar && NEGATION.matcher(normalized).find() != NEGATION.matcher(previous).find())
                kind = Kind.POLARITY;
            else kind = Kind.DETAIL;
            hints.put(normalized, new PassageDelta(kind, quote));
        }
        return hints.values().stream().sorted(Comparator.comparing(PassageDelta::kind)).limit(3).toList();
    }

    @Override public String toString() { return "PassageDelta[" + kind + "]"; }
}

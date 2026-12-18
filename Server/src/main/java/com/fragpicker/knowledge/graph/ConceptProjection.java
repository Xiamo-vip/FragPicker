package com.fragpicker.knowledge.graph;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.knowledge.index.IndexedChunk;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;

/** Runs under the owner's existing write lock. No model calls or media reads inside this transaction. */
@Service
@Profile("database")
@Transactional(propagation = Propagation.MANDATORY)
public class ConceptProjection {
    private static final int MAX_NODES = 24, MAX_PER_CHUNK = 5, MAX_OCCURRENCES = 4;
    private static final Pattern SPACE = Pattern.compile("\\s+");
    private static final Pattern WORK = Pattern.compile("《([^《》\\r\\n]{2,64})》");
    private static final Pattern TERM = Pattern.compile(
            "(?<![a-zA-Z0-9_])(?:[A-Z]{2,10}|[A-Z][a-z]+[A-Z][a-zA-Z0-9]*|C\\+\\+)(?![a-zA-Z0-9_])");
    private final ConceptMapper data;
    private final ObjectMapper json;
    private final boolean enabled;

    public ConceptProjection(ConceptMapper data, ObjectMapper json,
                             @Value("${fragpicker.knowledge.concepts.on-first-index:true}") boolean enabled) {
        this.data = data;
        this.json = json;
        this.enabled = enabled;
    }

    public List<Long> attached(long owner, long video) { return data.attached(owner, video); }

    public void prune(long owner, List<Long> previous) {
        if (!previous.isEmpty()) data.prune(owner, previous);
    }

    private record Candidate(String label, String kind, String origin, Pattern literal) {
        @Override public String toString() { return "Candidate[redacted]"; }
    }

    static String normalize(String value) {
        return SPACE.matcher(Normalizer.normalize(value, Normalizer.Form.NFKC).strip()).replaceAll(" ");
    }

    private void add(Map<String, Candidate> candidates, String text, String kind, String origin) {
        String label = normalize(text);
        String key = label.toLowerCase(Locale.ROOT);
        if (key.length() > 128 || key.codePoints().count() < 2 || key.codePoints().noneMatch(Character::isLetter)
                || key.codePoints().anyMatch(Character::isISOControl) || candidates.containsKey(key)) return;
        String prefix = key.matches("^[a-z0-9_].*") ? "(?<![a-z0-9_])" : "";
        String suffix = key.matches(".*[a-z0-9_]$") ? "(?![a-z0-9_])" : "";
        candidates.put(key, new Candidate(label, kind, origin, Pattern.compile(prefix + Pattern.quote(key) + suffix)));
    }

    private Map<String, Candidate> candidates(long owner, long video, List<IndexedChunk> chunks) {
        Map<String, Candidate> result = new LinkedHashMap<>();
        String keywords = data.keywords(owner, video);
        if (keywords != null) {
            try {
                var words = json.readTree(keywords);
                if (words.isArray()) for (var word : words) {
                    if (word.isTextual()) add(result, word.textValue(), "CONCEPT", "KEYWORD");
                    if (result.size() >= 100) break;
                }
            } catch (com.fasterxml.jackson.core.JsonProcessingException invalid) {
                // An unusable historical keyword list need not suppress literal titles and terms.
            }
        }
        for (var indexed : chunks) {
            var chunk = indexed.text();
            if (!direct(chunk.kind())) continue;
            String text = normalize(chunk.content());
            var work = WORK.matcher(text);
            while (result.size() < 140 && work.find()) add(result, work.group(1), "WORK", "LOCAL");
            var term = TERM.matcher(text);
            while (result.size() < 140 && term.find()) add(result, term.group(), "TERM", "LOCAL");
            if (result.size() >= 140) break;
        }
        return result;
    }

    private static boolean direct(String kind) { return "TRANSCRIPT".equals(kind) || "OCR".equals(kind); }

    public void project(long owner, long video, List<IndexedChunk> chunks, boolean first, List<Long> previous) {
        if (previous.isEmpty() && (!first || !enabled)) return;
        var names = candidates(owner, video, chunks);
        var resolved = new HashMap<String, Long>();
        var counts = new HashMap<Long, Integer>();
        for (int i = 0; i < chunks.size() && !names.isEmpty(); i++) {
            var chunk = chunks.get(i).text();
            if (!direct(chunk.kind())) continue;
            String text = normalize(chunk.content()).toLowerCase(Locale.ROOT);
            var hits = new TreeMap<Long, ConceptMapper.Link>();
            for (var entry : names.entrySet()) {
                var candidate = entry.getValue();
                String key = entry.getKey();
                if (resolved.size() >= MAX_NODES && !resolved.containsKey(key)) continue;
                if (!candidate.literal().matcher(text).find()) continue;
                long id = resolved.computeIfAbsent(key, name -> {
                    Long existing = data.resolve(owner, name);
                    if (existing != null) return existing;
                    data.create(owner, candidate.label(), candidate.kind());
                    data.aliasCreated(owner, name);
                    return Objects.requireNonNull(data.resolve(owner, name));
                });
                if (counts.getOrDefault(id, 0) < MAX_OCCURRENCES)
                    hits.putIfAbsent(id, new ConceptMapper.Link(id, candidate.origin()));
                if (hits.size() == MAX_PER_CHUNK) break;
            }
            if (hits.isEmpty()) continue;
            data.attach(owner, video, i, List.copyOf(hits.values()));
            var edges = new ArrayList<ConceptMapper.Edge>();
            for (long left : hits.keySet()) {
                counts.merge(left, 1, Integer::sum);
                for (long right : hits.tailMap(left, false).keySet()) edges.add(new ConceptMapper.Edge(left, right));
            }
            if (!edges.isEmpty()) data.relate(owner, video, i, edges);
        }
        prune(owner, previous);
    }
}

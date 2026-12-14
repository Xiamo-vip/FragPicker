package com.fragpicker.knowledge.similarity;

import com.fragpicker.knowledge.search.SearchService;
import com.fragpicker.knowledge.search.SearchResponse.Hit;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read within one snapshot. Never start discovery or persist pair scores from a chat turn. */
@Service
@Profile("database")
@Transactional(readOnly = true, timeout = 15)
public class SimilarKnowledgeReader {
    private final DiscoveryService discovery;
    private final ComparisonService comparisons;
    private final SearchService search;

    public SimilarKnowledgeReader(DiscoveryService discovery, ComparisonService comparisons, SearchService search) {
        this.discovery = discovery;
        this.comparisons = comparisons;
        this.search = search;
    }

    public DiscoveryService.Page candidates(long owner, long id) {
        return discovery.get(owner, id, null, 0, 5);
    }

    public record Evidence(String status, Hit current, Hit reference, List<PassageDelta> differences) {}
    public record Pair(String relation, boolean sampled, boolean invalidVectors, int total,
                       int possibleAdditions, List<Evidence> evidence) {}

    private static int priority(ContentComparison.Alignment pair) {
        if (pair.differences().stream().anyMatch(h -> h.kind() != PassageDelta.Kind.DETAIL)) return 0;
        return switch (pair.status()) {
            case "POSSIBLE_ADDITION" -> 1;
            case "CHECK_DIFFERENCES" -> 2;
            default -> 3;
        };
    }

    public Pair compare(long owner, long id, long ref) {
        if (id <= 0 || ref <= 0 || id == ref) throw new IllegalArgumentException();
        var result = ContentComparison.compare(comparisons.load(owner, id), comparisons.load(owner, ref));
        var passages = result.passages();
        int additions = (int) passages.stream().filter(p -> p.status().equals("POSSIBLE_ADDITION")).count();
        var selected = passages.stream()
                .sorted(Comparator.comparingInt(SimilarKnowledgeReader::priority)).limit(3).toList();
        var current = search.evidenceCards(owner, id, selected.stream().map(p -> p.current().ordinal()).toList());
        var reference = search.evidenceCards(owner, ref, selected.stream().map(p -> p.reference().ordinal()).toList());
        var evidence = new ArrayList<Evidence>();
        for (var p : selected) {
            var a = current.get(p.current().ordinal());
            var b = reference.get(p.reference().ordinal());
            if (a != null && b != null) evidence.add(new Evidence(p.status(), a, b, p.differences()));
        }
        return new Pair(result.relation(), result.sampled(), result.invalidVectors(), passages.size(), additions,
                List.copyOf(evidence));
    }
}

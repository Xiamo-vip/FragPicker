package com.fragpicker.knowledge.search;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import com.fragpicker.knowledge.index.UnicodeChunker;
import java.util.*;
import org.springframework.http.HttpStatus;

/** Rerank a bounded prefix of RRF candidates, never build a new source from model output. */
final class RerankStage {
    record Outcome(List<HybridIndex.Candidate> hits, SearchResponse.Ranking ranking) {}
    private final RerankClient client;
    RerankStage(RerankClient client) { this.client = client; }

    Outcome apply(SearchMapper data, SearchScope scope, List<HybridIndex.Candidate> hits, long deadline) {
        if (client == null) return new Outcome(hits, new SearchResponse.Ranking("DISABLED", null, 0, null));
        if (hits.isEmpty()) return new Outcome(hits, new SearchResponse.Ranking("EMPTY", null, 0, null));
        var selected = hits.stream().sorted(Comparator.comparingDouble(HybridIndex.Candidate::score).reversed()
                .thenComparingLong(h -> h.chunk().fragmentId()).thenComparingInt(h -> h.chunk().ordinal()))
                .limit(client.candidates()).toList();
        var keys = selected.stream().map(h -> key(h.chunk())).toList();
        var stamps = List.copyOf(data.stamps(scope, LocalEmbeddingService.MODEL_ID, UnicodeChunker.VERSION));
        verify(data, scope, selected, keys);
        double[] scores = null; String failure = null;
        try {
            scores = client.score(scope.query(), selected.stream().map(h -> h.chunk().content()).toList(),
                    deadline - java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(200));
        } catch (RerankClient.Failure e) { failure = e.getMessage(); }
        // Even failed inference must not bypass owner, filters or index generation checks.
        verify(data, scope, selected, keys);
        if (!stamps.equals(data.stamps(scope, LocalEmbeddingService.MODEL_ID, UnicodeChunker.VERSION))) throw changed();
        if (failure != null) return new Outcome(hits, new SearchResponse.Ranking("FALLBACK", null, selected.size(), failure));
        var byKey = new HashMap<HybridIndex.Key, Double>();
        for (int i = 0; i < selected.size(); i++) byKey.put(keys.get(i), .5 + .5 * scores[i]);
        // Unscored tail stays below the reranked prefix, preserving its original relative order.
        var result = hits.stream().map(h -> new HybridIndex.Candidate(h.chunk(),
                byKey.getOrDefault(key(h.chunk()), .49 * h.score()), h.cosine(), h.literal())).toList();
        return new Outcome(result, new SearchResponse.Ranking("APPLIED", RerankClient.MODEL, selected.size(), null));
    }
    private static HybridIndex.Key key(SearchChunk chunk) { return new HybridIndex.Key(chunk.fragmentId(), chunk.ordinal()); }
    private static void verify(SearchMapper data, SearchScope scope, List<HybridIndex.Candidate> selected, List<HybridIndex.Key> keys) {
        var rows = data.evidence(scope, LocalEmbeddingService.MODEL_ID, UnicodeChunker.VERSION, keys);
        var current = new HashMap<HybridIndex.Key, SearchChunk>();
        for (var row : rows) if (current.put(key(row), row) != null) throw changed();
        if (current.size() != selected.size()) throw changed();
        for (var hit : selected) {
            var old = hit.chunk(); var row = current.get(key(old));
            if (row == null || !Objects.equals(row.content(), old.content()) || !Objects.equals(row.startMs(), old.startMs())
                    || !Objects.equals(row.endMs(), old.endMs()) || !Objects.equals(row.sourceKind(), old.sourceKind())
                    || !Objects.equals(row.sourceOrdinal(), old.sourceOrdinal())) throw changed();
        }
    }
    private static ApiException changed() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_INDEX_CHANGED", "索引正在更新，请重试");
    }
}

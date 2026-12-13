package com.fragpicker.knowledge.search;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import com.fragpicker.knowledge.index.UnicodeChunker;
import com.fragpicker.knowledge.index.VectorCodec;
import java.io.IOException;
import java.util.*;
import org.apache.lucene.analysis.cjk.CJKAnalyzer;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.*;
import org.apache.lucene.index.*;
import org.apache.lucene.search.*;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.util.QueryBuilder;
import org.springframework.http.HttpStatus;

/** Single active in-memory generation, serialized by SearchService's search permit. */
final class HybridIndex implements AutoCloseable {
    private static final String MODEL = LocalEmbeddingService.MODEL_ID;
    private static final String VERSION = UnicodeChunker.VERSION;
    private static final int DEPTH = 256;

    record Key(long fragmentId, int ordinal) {}
    record Generation(long owner, List<SearchMapper.Stamp> stamps) {}
    record Candidate(SearchChunk chunk, double score, double cosine, boolean literal) {}
    private record Snapshot(Generation generation, ByteBuffersDirectory directory,
                            DirectoryReader reader) implements AutoCloseable {
        @Override public void close() throws IOException {
            try { reader.close(); } finally { directory.close(); }
        }
    }

    private Snapshot current;

    @Override public void close() throws IOException {
        var previous = current;
        current = null;
        if (previous != null) previous.close();
    }

    List<Candidate> find(SearchMapper data, SearchScope scope, float[] query, double threshold,
                         int maxChunks, long deadline) throws IOException {
        var generation = new Generation(scope.userId(), data.stamps(scope, MODEL, VERSION));
        if (generation.stamps().isEmpty()) {
            close();
            return List.of();
        }
        long total = generation.stamps().stream().mapToLong(SearchMapper.Stamp::chunkCount).sum();
        if (total > Math.min(maxChunks, 30000)) throw SearchService.tooLarge();
        if (current == null || !generation.equals(current.generation())) {
            var fresh = build(data, scope, generation, total, deadline);
            var old = current;
            current = fresh;
            if (old != null) old.close();
        }
        SearchService.checkDeadline(deadline);
        var reader = current.reader();
        if (reader.numDocs() == 0) return List.of();
        var searcher = new IndexSearcher(reader);
        var scores = new LinkedHashMap<Integer, Double>();
        try (var bigrams = new CJKAnalyzer(); var words = new StandardAnalyzer()) {
            var lexical = new QueryBuilder(bigrams).createBooleanQuery("body", scope.query());
            var basic = new QueryBuilder(words).createBooleanQuery("terms", scope.query(), BooleanClause.Occur.MUST);
            var combined = new BooleanQuery.Builder();
            if (lexical != null) combined.add(lexical, BooleanClause.Occur.SHOULD);
            if (basic != null) combined.add(basic, BooleanClause.Occur.SHOULD);
            accumulate(scores, searcher.search(combined.build(), DEPTH), 0);
        }
        SearchService.checkDeadline(deadline);
        // Lucene's DOT_PRODUCT score for unit float vectors is (1 + cosine) / 2.
        double floor = (1 + threshold) / 2;
        var nearest = searcher.search(new KnnFloatVectorQuery("vec", query, DEPTH), DEPTH);
        if (nearest.scoreDocs.length == 0 || nearest.scoreDocs[0].score < floor) {
            // A dense cluster of duplicate vectors can disconnect a rare neighbour in HNSW.
            nearest = exact(reader, query, floor, deadline);
        }
        accumulate(scores, nearest, floor);
        var stored = reader.storedFields();
        var keys = new LinkedHashMap<Key, Double>();
        for (var entry : scores.entrySet()) {
            var doc = stored.document(entry.getKey());
            keys.put(new Key(doc.getField("id").numericValue().longValue(),
                    doc.getField("ordinal").numericValue().intValue()), entry.getValue());
        }
        if (keys.isEmpty()) return List.of();
        SearchService.checkDeadline(deadline);
        // Never return content from the cache: re-check ownership, filters and current documents.
        var hits = new ArrayList<Candidate>();
        String needle = scope.query().toLowerCase(Locale.ROOT);
        for (var c : data.evidence(scope, MODEL, VERSION, new ArrayList<>(keys.keySet()))) {
            var vector = decode(c);
            double dot = 0;
            for (int i = 0; i < query.length; i++) dot += (double) vector[i] * query[i];
            double cosine = Math.max(-1, Math.min(1, dot));
            boolean literal = c.content().toLowerCase(Locale.ROOT).contains(needle);
            double rrf = keys.get(new Key(c.fragmentId(), c.ordinal())) * 61 / 2;
            double score = 0.75 * rrf + 0.15 * Math.max(0, cosine) + (literal ? 0.1 : 0);
            hits.add(new Candidate(c, score, cosine, literal));
        }
        if (!generation.stamps().equals(data.stamps(scope, MODEL, VERSION))) throw changed();
        return hits;
    }

    private static TopDocs exact(DirectoryReader reader, float[] query, double floor, long deadline) throws IOException {
        var order = Comparator.comparingDouble((ScoreDoc d) -> d.score).thenComparingInt(d -> -d.doc);
        var best = new PriorityQueue<ScoreDoc>(order);
        int matches = 0;
        for (var leaf : reader.leaves()) {
            var values = leaf.reader().getFloatVectorValues("vec");
            if (values == null) continue;
            for (int id = values.nextDoc(); id != DocIdSetIterator.NO_MORE_DOCS; id = values.nextDoc()) {
                if ((id & 255) == 0) SearchService.checkDeadline(deadline);
                float score = VectorSimilarityFunction.DOT_PRODUCT.compare(query, values.vectorValue());
                if (score < floor) continue;
                matches++;
                best.offer(new ScoreDoc(leaf.docBase + id, score));
                if (best.size() > DEPTH) best.poll();
            }
        }
        return new TopDocs(new TotalHits(matches, TotalHits.Relation.EQUAL_TO),
                best.stream().sorted(order.reversed()).toArray(ScoreDoc[]::new));
    }

    private static void accumulate(Map<Integer, Double> scores, TopDocs docs, double floor) {
        int rank = 0;
        for (var hit : docs.scoreDocs) {
            if (hit.score < floor) break;
            scores.merge(hit.doc, 1.0 / (60 + ++rank), Double::sum);
        }
    }

    private static Snapshot build(SearchMapper data, SearchScope scope, Generation generation,
                                  long total, long deadline) throws IOException {
        var directory = new ByteBuffersDirectory();
        try {
            long after = 0;
            int ordinal = -1, read = 0;
            try (var analyzer = new CJKAnalyzer(); var words = new StandardAnalyzer();
                 var writer = new IndexWriter(directory, new IndexWriterConfig(analyzer)
                         .setMergeScheduler(new SerialMergeScheduler()).setRAMBufferSizeMB(16))) {
                while (true) {
                    SearchService.checkDeadline(deadline);
                    var page = data.page(scope, MODEL, VERSION, after, ordinal, 256);
                    if (page.isEmpty()) break;
                    for (var c : page) {
                        if (++read > total) throw changed();
                        after = c.fragmentId();
                        ordinal = c.ordinal();
                        if (c.startMs() == null || c.endMs() == null ||
                                (c.endMs() <= c.startMs() && !"OCR".equals(c.sourceKind()))) continue;
                        var doc = new Document();
                        doc.add(new StoredField("id", after));
                        doc.add(new StoredField("ordinal", ordinal));
                        doc.add(new TextField("body", c.content(), Field.Store.NO));
                        doc.add(new TextField("terms", words.tokenStream("terms", c.content())));
                        doc.add(new KnnFloatVectorField("vec", decode(c), VectorSimilarityFunction.DOT_PRODUCT));
                        writer.addDocument(doc);
                    }
                }
            }
            if (read != total || !generation.stamps().equals(data.stamps(scope, MODEL, VERSION))) throw changed();
            SearchService.checkDeadline(deadline);
            return new Snapshot(generation, directory, DirectoryReader.open(directory));
        } catch (IOException | RuntimeException failure) {
            directory.close();
            throw failure;
        }
    }

    private static float[] decode(SearchChunk chunk) {
        try { return VectorCodec.decode(chunk.embedding()); }
        catch (IllegalArgumentException bad) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_INDEX_INVALID", "索引需要重新生成");
        }
    }

    private static ApiException changed() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_INDEX_CHANGED", "知识库正在更新，请重试");
    }
}

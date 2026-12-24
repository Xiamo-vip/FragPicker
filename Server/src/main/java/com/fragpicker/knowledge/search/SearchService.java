package com.fragpicker.knowledge.search;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fragpicker.common.api.ApiException;
import com.fragpicker.knowledge.EnrichmentResult.Category;
import com.fragpicker.knowledge.embedding.LocalEmbeddingService;
import com.fragpicker.knowledge.index.*;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.concurrent.Semaphore;

@Service
@Profile("database")
// A multi-page search sees one committed manifest while background publication swaps the next.
// Only local CPU inference occurs here, including the opt-in internal reranker. No cloud chat calls.
@org.springframework.transaction.annotation.Transactional(readOnly=true,
    isolation=org.springframework.transaction.annotation.Isolation.REPEATABLE_READ,timeout=65)
public class SearchService {
    private static final int PAGE_SIZE = 256;
    private static final Comparator<Ranked> ORDER = Comparator.comparingDouble(Ranked::score).thenComparing(r -> r.chunk().fragmentId(), Comparator.reverseOrder());
    private final HybridIndex hybrid = new HybridIndex();
    @jakarta.annotation.PreDestroy
    void releaseIndex() throws java.io.IOException { hybrid.close(); }

    private final SearchMapper data;
    private final LocalEmbeddingService embeddings;
    private final SearchProperties properties;
    private final ObjectMapper json;
    private final RerankStage rerank;
    private final Semaphore active = new Semaphore(1);
    public SearchService(SearchMapper data, @Lazy LocalEmbeddingService embeddings, SearchProperties properties, ObjectMapper json) {
        this(data, embeddings, properties, json, new RerankStage(null));
    }
    @org.springframework.beans.factory.annotation.Autowired
    public SearchService(SearchMapper data, @Lazy LocalEmbeddingService embeddings, SearchProperties properties,
                         ObjectMapper json, org.springframework.beans.factory.ObjectProvider<RerankClient> client) {
        this(data, embeddings, properties, json, new RerankStage(client.getIfAvailable()));
    }
    SearchService(SearchMapper data, LocalEmbeddingService embeddings, SearchProperties properties, ObjectMapper json, RerankStage rerank) {
        properties.validate(); this.data = data; this.embeddings = embeddings; this.properties = properties; this.json = json;
        this.rerank = rerank;
    }
    public record NoteResult(List<NoteCard> items) {}
    public record NoteCard(long fragmentId, long segmentId, String title, String author, java.time.LocalDate businessDate,
                           String videoMediaPath, String coverMediaPath, SearchResponse.Match match) {
        @Override public String toString() { return "NoteCard[content=REDACTED]"; }
    }

    public NoteResult notes(long userId, SearchRequest request, int perVideo) {
        if (perVideo < 1 || perVideo > 10) throw invalid();
        var scope = validate(userId, request);
        return new NoteResult(data.notes(scope, perVideo).stream().map(row -> {
            String path = "/api/v1/fragments/" + row.fragmentId() + "/media?kind=";
            // The rank is for presentation only. Keep the durable BIGINT segment id separate.
            var match = new SearchResponse.Match(row.noteRank() - 1, "USER_NOTE", null,
                    row.startMs(), row.endMs(), row.note());
            return new NoteCard(row.fragmentId(), row.segmentId(), row.title(), row.author(), row.businessDate(),
                    row.video() ? path + "VIDEO" : null, row.cover() ? path + "COVER" : null, match);
        }).toList());
    }

    public record VisualResult(List<VisualCard> items) {}
    public record VisualCard(long fragmentId, String title, String author, java.time.LocalDate businessDate,
                             String videoMediaPath, String coverMediaPath, SearchResponse.Match match) {
        @Override public String toString() { return "VisualCard[content=REDACTED]"; }
    }

    public VisualResult visual(long userId, SearchRequest request, int perVideo) {
        if (perVideo < 1 || perVideo > 10) throw invalid();
        var scope = validate(userId, request);
        return new VisualResult(data.visual(scope, perVideo).stream().map(row -> {
            String path = "/api/v1/fragments/" + row.fragmentId() + "/media?kind=";
            // A frame proves a point in time, not how long the displayed text remained visible.
            var match = new SearchResponse.Match(Math.toIntExact(row.atMs()), "OCR", null,
                    row.atMs(), null, row.excerpt());
            return new VisualCard(row.fragmentId(), row.title(), row.author(), row.businessDate(),
                    path + "VIDEO", row.cover() ? path + "COVER" : null, match);
        }).toList());
    }

    public SearchResponse search(long userId, SearchRequest request) {
        return execute(userId, request, 0, false);
    }
    public SearchResponse segments(long userId, SearchRequest request, int perVideo) {
        if (perVideo < 1 || perVideo > 10) throw invalid();
        return execute(userId, request, perVideo, false);
    }
    public SearchResponse hybridSegments(long userId, SearchRequest request, int perVideo) {
        if (perVideo < 1 || perVideo > 10) throw invalid();
        return execute(userId, request, perVideo, true);
    }
    public SearchResponse rerankedSegments(long userId, SearchRequest request, int perVideo) {
        if (perVideo < 1 || perVideo > 10) throw invalid();
        return execute(userId, request, perVideo, true, true);
    }
    private SearchResponse execute(long userId, SearchRequest request, int perVideo, boolean useHybrid) {
        return execute(userId, request, perVideo, useHybrid, false);
    }
    private SearchResponse execute(long userId, SearchRequest request, int perVideo, boolean useHybrid, boolean useRerank) {
        var scope = validate(userId, request);
        if (!active.tryAcquire()) throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "SEARCH_BUSY", "搜索正在处理，请稍后重试");
        try { return retrieve(scope, perVideo, useHybrid, useRerank); }
        catch (ApiException known) { throw known; }
        catch (Exception failure) { throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_UNAVAILABLE", "搜索暂时不可用，请稍后重试"); }
        finally { active.release(); }
    }
    private SearchResponse retrieve(SearchScope scope, int perVideo, boolean useHybrid, boolean useRerank) throws java.io.IOException {
        long deadline = System.nanoTime() + properties.timeout().toNanos();
        long count = data.countChunks(scope, LocalEmbeddingService.MODEL_ID, UnicodeChunker.VERSION);
        checkDeadline(deadline);
        if (count == 0) {
            if (useHybrid) hybrid.close();
            return new SearchResponse(List.of(), 0, new SearchResponse.Ranking(useRerank ? "EMPTY" : "NOT_REQUESTED", null, 0, null));
        }
        if (count > properties.maxChunks()) throw tooLarge();
        float[] query = embeddings.embedQuery(scope.query()).vector(); VectorCodec.encode(query);
        var top = new PriorityQueue<List<Ranked>>(Comparator.comparing(List::getFirst, ORDER));
        if (useHybrid) {
            var hits = hybrid.find(data, scope, query, properties.minSimilarity(), properties.maxChunks(), deadline);
            // Short concept labels can be closer to a document than to a prefixed question.
            if (hits.isEmpty() && scope.query().codePointCount(0, scope.query().length()) <= 16) {
                checkDeadline(deadline);
                var concept = embeddings.embedDocument(scope.query()).vector();
                VectorCodec.encode(concept);
                hits = hybrid.find(data, scope, concept, properties.minSimilarity(), properties.maxChunks(), deadline);
            }
            var ranking = new SearchResponse.Ranking("NOT_REQUESTED", null, 0, null);
            if (useRerank) {
                var outcome = rerank.apply(data, scope, hits, deadline); hits = outcome.hits(); ranking = outcome.ranking();
            }
            var groups = new LinkedHashMap<Long, List<Ranked>>();
            for (var hit : hits) {
                groups.computeIfAbsent(hit.chunk().fragmentId(), ignored -> new ArrayList<>())
                        .add(new Ranked(hit.chunk(), hit.score(), hit.cosine(), hit.literal()));
            }
            groups.values().forEach(group -> finishVideo(top, group, scope.limit(), perVideo));
            var response = present(scope, top, hits.size(), deadline);
            return new SearchResponse(response.items(), response.scannedChunks(), ranking);
        }
        var candidates = new ArrayList<Ranked>();
        long current = -1, afterFragment = 0; int afterOrdinal = -1, scanned = 0;
        while (true) {
            checkDeadline(deadline);
            var page = data.page(scope, LocalEmbeddingService.MODEL_ID, UnicodeChunker.VERSION, afterFragment, afterOrdinal, PAGE_SIZE);
            if (page.isEmpty()) break;
            for (var chunk : page) {
                if (++scanned > properties.maxChunks()) throw tooLarge();
                if (current != chunk.fragmentId()) {
                    finishVideo(top, candidates, scope.limit(), perVideo);
                    current = chunk.fragmentId();
                }
                if (perVideo > 0 && (chunk.startMs() == null || chunk.endMs() == null || (chunk.endMs() <= chunk.startMs() && !"OCR".equals(chunk.sourceKind())))) continue;
                float[] vector;
                try { vector = VectorCodec.decode(chunk.embedding()); }
                catch (IllegalArgumentException corrupt) { throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_INDEX_INVALID", "索引需要重新生成"); }
                double cosine = 0; for (int i = 0; i < query.length; i++) cosine += (double) query[i] * vector[i]; cosine = Math.max(-1, Math.min(1, cosine));
                boolean literal = chunk.content().toLowerCase(Locale.ROOT).contains(scope.query().toLowerCase(Locale.ROOT));
                if (cosine < properties.minSimilarity() && !literal) continue;
                // Keep no embedding buffers after scoring a page.
                var evidence = new SearchChunk(chunk.fragmentId(), chunk.ordinal(), chunk.sourceKind(), chunk.sourceOrdinal(),
                        chunk.startMs(), chunk.endMs(), chunk.content(), null);
                var ranked = new Ranked(evidence, Math.min(1, Math.max(0, cosine) + (literal ? properties.literalBoost() : 0)), cosine, literal);
                if (perVideo > 0 || candidates.isEmpty()) candidates.add(ranked);
                else if (ranked.score() > candidates.getFirst().score()) candidates.set(0, ranked);
            }
            var last = page.getLast(); afterFragment = last.fragmentId(); afterOrdinal = last.ordinal();
        }
        finishVideo(top, candidates, scope.limit(), perVideo);
        return present(scope, top, scanned, deadline);
    }

    /** Rehydrate exact timed citations with the same owner and index checks as search. */
    public Map<Integer, SearchResponse.Hit> evidenceCards(long owner, long id, List<Integer> ordinals) {
        if (owner < 1 || id < 1 || ordinals.size() > 3) throw invalid();
        if (ordinals.isEmpty()) return Map.of();
        long deadline = System.nanoTime() + properties.timeout().toNanos();
        var scope = new SearchScope(owner, "", null, null, null, null, null, 3);
        var keys = ordinals.stream().distinct().map(n -> new HybridIndex.Key(id, n)).toList();
        var rows = data.evidence(scope, LocalEmbeddingService.MODEL_ID, UnicodeChunker.VERSION, keys);
        if (rows.isEmpty()) return Map.of();
        var top = new PriorityQueue<List<Ranked>>(Comparator.comparing(List::getFirst, ORDER));
        top.add(rows.stream().map(row -> new Ranked(row, 0, 0, false)).toList());
        var cards = new HashMap<Integer, SearchResponse.Hit>();
        for (var hit : present(scope, top, rows.size(), deadline).items())
            cards.put(hit.match().chunkOrdinal(), hit);
        return cards;
    }

    private SearchResponse present(SearchScope scope, PriorityQueue<List<Ranked>> top, int scanned, long deadline) {
        var result = new ArrayList<SearchResponse.Hit>();
        for (var group : top.stream().sorted(top.comparator().reversed()).toList()) {
            checkDeadline(deadline);
            var card = data.card(scope, LocalEmbeddingService.MODEL_ID, UnicodeChunker.VERSION, group.getFirst().chunk().fragmentId());
            if (card == null) continue; // Deletion or state/filter changes during this search.
            List<Category> categories;
            try {
                var nodes = json.readTree(card.categories()); if (!nodes.isArray() || nodes.size() < 1 || nodes.size() > 3) throw new IllegalArgumentException();
                categories = new ArrayList<>(); for (var node : nodes) { if (!node.isTextual()) throw new IllegalArgumentException(); categories.add(Category.valueOf(node.asText())); }
            } catch (Exception corrupt) { throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_INDEX_INVALID", "索引需要重新生成"); }
            String media = "/api/v1/fragments/" + card.fragmentId() + "/media?kind=";
            for (var ranked : group) {
                var chunk = ranked.chunk();
                result.add(new SearchResponse.Hit(card.fragmentId(), card.title() == null || card.title().isBlank() ? "未命名视频" : card.title(), card.author(), card.businessDate(), card.summary(), categories,
                        card.video() ? media + "VIDEO" : null, card.cover() ? media + "COVER" : null, ranked.score(), ranked.cosine(), ranked.literal(),
                        new SearchResponse.Match(chunk.ordinal(), chunk.sourceKind(), chunk.sourceOrdinal(), chunk.startMs(), "OCR".equals(chunk.sourceKind()) ? null : chunk.endMs(), chunk.content()), card.introduction()));
            }
        }
        checkDeadline(deadline); return new SearchResponse(result, scanned);
    }
    private static void finishVideo(PriorityQueue<List<Ranked>> top, List<Ranked> candidates, int limit, int perVideo) {
        if (candidates.isEmpty()) return;
        top.offer(perVideo == 0 ? List.of(candidates.getFirst()) : distinctIntervals(candidates, perVideo));
        if (top.size() > limit) top.poll();
        candidates.clear();
    }

    // Select by relevance, extending a transcript hit only with adjacent matching sentences.
    // A broad chapter must not swallow higher-ranked, more precise transcript hits.
    private static List<Ranked> distinctIntervals(List<Ranked> hits, int count) {
        var ordered = new ArrayList<>(hits);
        ordered.sort(ORDER.reversed().thenComparingInt(r -> r.chunk().ordinal()));
        var selected = new ArrayList<Ranked>();
        var byOrdinal = new HashMap<Integer, SearchChunk>();
        for (var hit : hits) byOrdinal.put(hit.chunk().ordinal(), hit.chunk());
        for (var hit : ordered) {
            var anchor = hit.chunk();
            if (overlaps(selected, anchor)) continue;
            var first = anchor;
            var last = anchor;
            if ("TRANSCRIPT".equals(anchor.sourceKind())) {
                var before = byOrdinal.get(anchor.ordinal() - 1);
                var after = byOrdinal.get(anchor.ordinal() + 1);
                if (adjacent(before, anchor) && !overlaps(selected, before)) first = before;
                if (adjacent(anchor, after) && !overlaps(selected, after)) last = after;
            }
            String text = (first == anchor ? "" : first.content() + " ") + anchor.content()
                    + (last == anchor ? "" : " " + last.content());
            var interval = new SearchChunk(anchor.fragmentId(), anchor.ordinal(), anchor.sourceKind(), anchor.sourceOrdinal(),
                    first.startMs(), last.endMs(), text, null);
            if (overlaps(selected, interval)) interval = anchor;
            selected.add(new Ranked(interval, hit.score(), hit.cosine(), hit.literal()));
            if (selected.size() == count) break;
        }
        return selected;
    }
    private static boolean adjacent(SearchChunk left, SearchChunk right) {
        return left != null && right != null && "TRANSCRIPT".equals(left.sourceKind()) && "TRANSCRIPT".equals(right.sourceKind())
                && left.sourceOrdinal() != null && right.sourceOrdinal() != null && right.sourceOrdinal() == left.sourceOrdinal() + 1
                && right.startMs() >= left.endMs() && right.startMs() - left.endMs() <= 1000;
    }
    private static boolean overlaps(List<Ranked> selected, SearchChunk chunk) {
        return selected.stream().anyMatch(r -> r.chunk().startMs().equals(chunk.startMs())
                || (r.chunk().startMs() < chunk.endMs() && chunk.startMs() < r.chunk().endMs()));
    }
    static SearchScope validate(long userId, SearchRequest request) {
        if (userId < 1 || request == null) throw invalid();
        String query = checked(request.query(), 256); if (query == null) throw invalid();
        int limit = request.limit() == null ? 10 : request.limit(); if (limit < 1 || limit > 20) throw invalid();
        for (var date : new java.time.LocalDate[]{request.fromDate(), request.toDate()}) if (date != null && (date.getYear() < 1000 || date.getYear() > 9999)) throw invalid();
        if (request.fromDate() != null && request.toDate() != null && request.fromDate().isAfter(request.toDate())) throw invalid();
        String kind = request.intentKind();
        if (kind != null) {
            try { com.fragpicker.knowledge.intent.IntentService.Kind.valueOf(kind); }
            catch (IllegalArgumentException bad) { throw invalid(); }
        }
        String label = checked(request.intentKeyword(), 80);
        if (label != null) {
            if (kind != null && !"CUSTOM".equals(kind)) throw invalid();
            if (label.codePoints().anyMatch(c -> Character.getType(c) == Character.SURROGATE)
                    || label.codePoints().noneMatch(c -> !Character.isSpaceChar(c) && !Character.isWhitespace(c)
                    && Character.getType(c) != Character.FORMAT)) throw invalid();
            kind = "CUSTOM";
        }
        if (request.platform() != null && request.platform().codePoints().anyMatch(Character::isISOControl)) throw invalid();
        String platform = checked(request.platform(), 32);
        if (platform != null) {
            try { platform = SearchPlatform.valueOf(platform.toUpperCase(Locale.ROOT)).name(); }
            catch (IllegalArgumentException bad) { throw invalid(); }
        }
        if (request.topicId() != null && request.topicId() < 1) throw invalid();
        return new SearchScope(userId, query, request.fromDate(), request.toDate(),
                request.category() == null ? null : request.category().name(), checked(request.author(), 100),
                checked(request.keyword(), 64), limit, kind, label, platform, request.topicId());
    }
    private static String checked(String value, int max) {
        if (value == null) return null; String text = value.strip(); if (text.isEmpty() || text.codePointCount(0, text.length()) > max || text.codePoints().anyMatch(Character::isISOControl)) throw invalid(); return text;
    }
    static ApiException invalid() { return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_SEARCH", "请检查搜索文字、日期和筛选条件"); }
    static ApiException tooLarge() { return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_SCOPE_TOO_LARGE", "搜索范围过大，请缩小日期或筛选条件"); }
    static void checkDeadline(long deadline) { if (System.nanoTime() > deadline) throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_TIMEOUT", "搜索超时，请缩小范围后重试"); }
    private record Ranked(SearchChunk chunk, double score, double cosine, boolean literal) { }
}

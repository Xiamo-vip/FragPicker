package com.fragpicker.knowledge.search;

import com.fragpicker.common.api.ApiException;
import com.fragpicker.integration.visual.VisualClient;
import com.fragpicker.integration.visual.VisualProperties;
import com.fragpicker.knowledge.index.VectorCodec;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

@Service
@Profile("database")
public class ImageSearchService {
    public record Result(List<Card> items, int scannedFrames) {}
    public record Card(long fragmentId, String title, String author, LocalDate businessDate, String videoMediaPath,
                       String coverMediaPath, double similarity, SearchResponse.Match match) {
        @Override public String toString() { return "ImageCard[REDACTED]"; }
    }
    private record Hit(Card card, String hash) {}
    private static final int PAGE = 128;
    private static final Comparator<Hit> BEST = Comparator.comparingDouble((Hit h) -> h.card.similarity).reversed()
            .thenComparingLong(h -> h.card.fragmentId).thenComparingLong(h -> h.card.match.startMs());
    private final ImageSearchMapper data;
    private final ObjectProvider<VisualClient> clients;
    private final VisualProperties visual;
    private final SearchProperties limits;
    private final double threshold;
    private final Semaphore active = new Semaphore(1);

    public ImageSearchService(ImageSearchMapper data, ObjectProvider<VisualClient> clients, VisualProperties visual,
                              SearchProperties limits,
                              @Value("${fragpicker.knowledge.search.image-min-similarity:0.30}") double threshold) {
        if (!Double.isFinite(threshold) || threshold < 0 || threshold > 1)
            throw new IllegalStateException("Invalid image threshold");
        this.data = data;
        this.clients = clients;
        this.visual = visual;
        this.limits = limits;
        this.threshold = threshold;
    }

    public Result search(long user, SearchRequest request, int perVideo) {
        var scope = SearchService.validate(user, request);
        if (perVideo < 1 || perVideo > 10) throw SearchService.invalid();
        if (!visual.enabled() || !visual.semantic())
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "IMAGE_SEARCH_DISABLED", "尚未开启画面语义搜索，可切换到画面文字");
        if (!active.tryAcquire())
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "SEARCH_BUSY", "画面检索繁忙，请稍后重试");
        try {
            long deadline = System.nanoTime() + limits.timeout().toNanos();
            var query = clients.getObject().embedText(scope.query());
            return scan(scope, query, perVideo, deadline);
        } catch (ApiException known) {
            throw known;
        } catch (Exception failure) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "IMAGE_SEARCH_UNAVAILABLE", "画面语义检索暂不可用，请稍后重试");
        } finally {
            active.release();
        }
    }

    private Result scan(SearchScope scope, VisualClient.Embedding query, int perVideo, long deadline) {
        // Pages are ordered by video and timestamp. Keep only the best videos and one bounded current group.
        var top = new PriorityQueue<List<Hit>>(Comparator.comparing(List::getFirst, BEST.reversed()));
        var group = new ArrayList<Hit>();
        long fragment = 0, at = -1;
        int scanned = 0;
        while (true) {
            SearchService.checkDeadline(deadline);
            var rows = data.page(scope, query.model(), fragment, at, PAGE);
            for (var row : rows) {
                if (++scanned > limits.maxChunks()) throw SearchService.tooLarge();
                if (row.fragmentId() != fragment) {
                    finish(top, group, scope.limit());
                    group.clear();
                }
                fragment = row.fragmentId();
                at = row.atMs();
                double score = query.similarity(new VisualClient.Embedding(VisualClient.Status.OK,
                        query.model(), VectorCodec.decode(row.vectorBytes())));
                if (score < threshold) continue;
                String path = "/api/v1/fragments/" + fragment + "/media?kind=";
                String label = row.excerpt() == null ? "相似画面 · 请回看原片核对" : "相似画面 · 画面文字：" + row.excerpt();
                var match = new SearchResponse.Match(Math.toIntExact(at), "IMAGE_SIMILARITY", null, at, null, label);
                var card = new Card(fragment, row.title(), row.author(), row.businessDate(), path + "VIDEO",
                        row.cover() ? path + "COVER" : null, score, match);
                var hit = new Hit(card, row.sha256());
                var duplicate = group.stream().filter(h -> h.hash.equals(hit.hash)).findFirst().orElse(null);
                if (duplicate != null && BEST.compare(duplicate, hit) <= 0) continue;
                if (duplicate != null) group.remove(duplicate);
                group.add(hit);
                group.sort(BEST);
                if (group.size() > perVideo) group.removeLast();
            }
            SearchService.checkDeadline(deadline);
            if (rows.size() < PAGE) break;
        }
        finish(top, group, scope.limit());
        return new Result(top.stream().sorted(Comparator.comparing(List::getFirst, BEST))
                .flatMap(List::stream).map(Hit::card).toList(), scanned);
    }

    private static void finish(Queue<List<Hit>> top, List<Hit> group, int limit) {
        if (group.isEmpty()) return;
        top.add(List.copyOf(group));
        if (top.size() > limit) top.remove();
    }
}

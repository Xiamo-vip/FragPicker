package com.fragpicker.knowledge.search;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import java.time.LocalDate;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/search")
public class UnifiedSearchController {
    private final SearchService search;
    private final ImageSearchService images;
    private final UnifiedRerankService reranker;

    public UnifiedSearchController(SearchService search, ImageSearchService images) {
        this(search, images, null);
    }
    @org.springframework.beans.factory.annotation.Autowired
    public UnifiedSearchController(SearchService search, ImageSearchService images, UnifiedRerankService reranker) {
        this.search = search;
        this.images = images;
        this.reranker = reranker;
    }

    public enum Channel { HYBRID, NOTES, SCREEN, IMAGES }
    public record Evidence(Channel channel, Long segmentId, SearchResponse.Match match) {
        @Override public String toString() { return "Evidence[" + channel + "]"; }
    }
    public record Item(long fragmentId, String title, String author, LocalDate businessDate,
                       String videoMediaPath, String coverMediaPath, SearchResponse.Match match,
                       List<Evidence> evidence, double score,
                       @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) Double rerankScore) {
        public Item(long id, String title, String author, LocalDate date, String video, String cover,
                    SearchResponse.Match match, List<Evidence> evidence, double score) {
            this(id,title,author,date,video,cover,match,evidence,score,null);
        }
        public Item { evidence = List.copyOf(evidence); }
        @Override public String toString() { return "Item[" + fragmentId + "]"; }
    }
    public record Result(List<Item> items, Map<Channel, String> unavailable, SearchResponse.Ranking ranking, String policy) {
        public Result(List<Item> items, Map<Channel,String> unavailable) {
            this(items,unavailable,new SearchResponse.Ranking("NOT_REQUESTED",null,0,null),"RRF");
        }
        public Result { items=List.copyOf(items);unavailable=Map.copyOf(unavailable); }
    }
    public enum Mode { RRF, LOCAL_RERANK }
    record Snapshot(List<Item> points, Map<Channel,String> unavailable) {}

    @PostMapping("/unified")
    public ResponseEntity<Result> unified(@AuthenticationPrincipal CurrentUser user, @RequestBody SearchRequest request,
                                          @RequestParam(defaultValue = "3") int perVideo,
                                          @RequestParam(defaultValue = "RRF") Mode mode) {
        if (mode == Mode.RRF) return unified(user, request, perVideo);
        if (reranker != null) return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reranker.search(user.id(),request,perVideo));
        var base=unified(user,request,perVideo).getBody();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Result(base.items(),base.unavailable(),
                new SearchResponse.Ranking("DISABLED",null,0,null),"RRF"));
    }

    public ResponseEntity<Result> unified(CurrentUser user, SearchRequest request, int perVideo) {
        if (perVideo < 1 || perVideo > 10) throw SearchService.invalid();
        long owner = user.id();
        var scope = SearchService.validate(owner, request);
        var snapshot=collect(owner,request,search,images);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new Result(choose(ordered(snapshot.points()),scope.limit(),perVideo), snapshot.unavailable()));
    }

    static Snapshot collect(long owner, SearchRequest request, SearchService search, ImageSearchService images) {
        var scope=SearchService.validate(owner,request);
        // Retrieve beyond the final video cutoff so a consensus hit can rise across channels.
        var pool = new SearchRequest(scope.query(), scope.fromDate(), scope.toDate(), request.category(),
                scope.author(), scope.keyword(), 20, scope.intentKind(), scope.intentKeyword(), scope.platform(), scope.topicId());
        var fusion = new Fusion();
        var unavailable = new EnumMap<Channel, String>(Channel.class);
        try {
            for (var h : search.hybridSegments(owner, pool, 10).items()) {
                fusion.add(h.fragmentId(), h.title(), h.author(), h.businessDate(), h.videoMediaPath(),
                        h.coverMediaPath(), new Evidence(Channel.HYBRID, null, h.match()));
            }
        } catch (ApiException e) {
            recordFailure(unavailable, Channel.HYBRID, e);
        }
        for (var n : search.notes(owner, pool, 10).items()) {
            fusion.add(n.fragmentId(), n.title(), n.author(), n.businessDate(), n.videoMediaPath(),
                    n.coverMediaPath(), new Evidence(Channel.NOTES, n.segmentId(), n.match()));
        }
        for (var v : search.visual(owner, pool, 10).items()) {
            fusion.add(v.fragmentId(), v.title(), v.author(), v.businessDate(), v.videoMediaPath(),
                    v.coverMediaPath(), new Evidence(Channel.SCREEN, null, v.match()));
        }
        try {
            for (var i : images.search(owner, pool, 10).items()) {
                fusion.add(i.fragmentId(), i.title(), i.author(), i.businessDate(), i.videoMediaPath(),
                        i.coverMediaPath(), new Evidence(Channel.IMAGES, null, i.match()));
            }
        } catch (ApiException e) {
            recordFailure(unavailable, Channel.IMAGES, e);
        }
        return new Snapshot(fusion.all(), Map.copyOf(unavailable));
    }

    static List<Item> ordered(List<Item> points) {
        return points.stream().sorted(Comparator.comparingDouble(Item::score).reversed()
                .thenComparingLong(Item::fragmentId).thenComparingLong(i -> i.match().startMs())).toList();
    }
    // Input order is authoritative. Model scores are not comparable to image cosine or RRF.
    static List<Item> choose(List<Item> ordered, int limit, int perVideo) {
        var groups=new LinkedHashMap<Long,List<Item>>();
        for(var point:ordered)groups.computeIfAbsent(point.fragmentId(), ignored->new ArrayList<>()).add(point);
        return groups.values().stream().limit(limit).flatMap(group->group.stream().limit(perVideo)).toList();
    }

    private static void recordFailure(Map<Channel, String> unavailable, Channel channel, ApiException error) {
        if (error.status() != HttpStatus.SERVICE_UNAVAILABLE && error.status() != HttpStatus.TOO_MANY_REQUESTS)
            throw error;
        unavailable.put(channel, error.code());
    }

    private static final class Fusion {
        private final Map<Long, Map<Long, Point>> videos = new LinkedHashMap<>();
        private final Map<Channel, Integer> ranks = new EnumMap<>(Channel.class);

        void add(long id, String title, String author, LocalDate date, String video, String cover, Evidence hit) {
            var points = videos.computeIfAbsent(id, key -> new LinkedHashMap<>());
            var point = points.computeIfAbsent(hit.match().startMs(),
                    key -> new Point(id, title, author, date, video, cover));
            // A channel gets a single vote per timestamp even if several notes start together.
            if (point.votes.add(hit.channel())) {
                point.score += 1.0 / (60 + ranks.merge(hit.channel(), 1, Integer::sum));
            }
            point.evidence.add(hit);
        }

        List<Item> all() {
            return videos.values().stream()
                    .flatMap(points -> points.values().stream().map(Point::item)).toList();
        }
    }

    private static final class Point {
        final long id;
        final String title, author, video, cover;
        final LocalDate date;
        final Set<Channel> votes = EnumSet.noneOf(Channel.class);
        final List<Evidence> evidence = new ArrayList<>();
        double score;

        Point(long id, String title, String author, LocalDate date, String video, String cover) {
            this.id = id;
            this.title = title;
            this.author = author;
            this.date = date;
            this.video = video;
            this.cover = cover;
        }

        Item item() {
            // Keep the original time span of the primary source, not a fabricated combined interval.
            return new Item(id, title, author, date, video, cover, evidence.getFirst().match(),
                    List.copyOf(evidence), score);
        }
    }
}

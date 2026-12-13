package com.fragpicker.knowledge.search;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1")
public class SearchController {
    private final SearchService search;
    private final ImageSearchService images;

    public SearchController(SearchService search, ImageSearchService images) {
        this.search = search;
        this.images = images;
    }

    @PostMapping("/search/images")
    public ResponseEntity<ImageSearchService.Result> images(@AuthenticationPrincipal CurrentUser user,
            @RequestBody SearchRequest request, @RequestParam(defaultValue = "3") int perVideo) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(images.search(user.id(), request, perVideo));
    }

    @PostMapping("/search/notes")
    public ResponseEntity<SearchService.NoteResult> notes(@AuthenticationPrincipal CurrentUser user,
            @RequestBody SearchRequest request, @RequestParam(defaultValue = "3") int perVideo) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(search.notes(user.id(), request, perVideo));
    }

    @PostMapping("/search/visual")
    public ResponseEntity<SearchService.VisualResult> visual(@AuthenticationPrincipal CurrentUser user,
            @RequestBody SearchRequest request, @RequestParam(defaultValue = "3") int perVideo) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(search.visual(user.id(), request, perVideo));
    }
    public enum Mode { BASELINE, HYBRID }

    @PostMapping("/search/segments")
    public ResponseEntity<SearchResponse> segments(@AuthenticationPrincipal CurrentUser user, @RequestBody SearchRequest request,
                                                    @RequestParam(defaultValue = "BASELINE") Mode mode,
                                                    @RequestParam(name = "perVideo", defaultValue = "3") int perVideo) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(mode == Mode.HYBRID
                ? search.hybridSegments(user.id(), request, perVideo) : search.segments(user.id(), request, perVideo));
    }
    @PostMapping("/fragments/search")
    public ResponseEntity<SearchResponse> search(@AuthenticationPrincipal CurrentUser user, @RequestBody SearchRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(search.search(user.id(), request));
    }
}

package com.fragpicker.learning.topic;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.knowledge.segment.SegmentService.Saved;
import com.fragpicker.learning.topic.TopicService.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/topics")
public class TopicController {
    private final TopicService service;
    public TopicController(TopicService service) { this.service = service; }
    @PostMapping
    public ResponseEntity<Topic> create(@AuthenticationPrincipal CurrentUser user, @RequestBody Create input) {
        return ok(service.create(user.id(), input));
    }
    @GetMapping
    public ResponseEntity<Page<Topic>> page(@AuthenticationPrincipal CurrentUser user,
            @RequestParam(required=false) String keyword, @RequestParam(required=false) Long fragmentId,
            @RequestParam(required=false) Long before, @RequestParam(defaultValue="20") int limit) {
        return ok(service.page(user.id(), keyword, fragmentId, before, limit));
    }
    @GetMapping("/{id}")
    public ResponseEntity<Topic> get(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
        return ok(service.get(user.id(), id));
    }
    @PutMapping("/{id}")
    public ResponseEntity<Topic> edit(@AuthenticationPrincipal CurrentUser user, @PathVariable long id, @RequestBody Edit input) {
        return ok(service.edit(user.id(), id, input));
    }
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
                                      @RequestParam(required=false) Long expectedRevision) {
        service.delete(user.id(), id, expectedRevision);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
    @PutMapping("/{id}/fragments/{fragmentId}")
    public ResponseEntity<Topic> add(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
                                    @PathVariable long fragmentId, @RequestBody Membership input) {
        return ok(service.add(user.id(), id, fragmentId, input));
    }
    @DeleteMapping("/{id}/fragments/{fragmentId}")
    public ResponseEntity<Topic> remove(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
            @PathVariable long fragmentId, @RequestParam(required=false) Long expectedRevision) {
        return ok(service.remove(user.id(), id, fragmentId, expectedRevision));
    }
    @GetMapping("/{id}/fragments")
    public ResponseEntity<Page<Video>> videos(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
            @RequestParam(required=false) Long before, @RequestParam(defaultValue="20") int limit,
            @RequestParam(required=false) String keyword) {
        return ok(service.videos(user.id(), id, before, limit, keyword));
    }
    @GetMapping("/{id}/segments")
    public ResponseEntity<Page<Saved>> segments(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
            @RequestParam(required=false) Long fragmentId, @RequestParam(required=false) Long before,
            @RequestParam(defaultValue="20") int limit, @RequestParam(required=false) String keyword) {
        return ok(service.segments(user.id(), id, fragmentId, before, limit, keyword));
    }
    private <T> ResponseEntity<T> ok(T body) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body); }
}

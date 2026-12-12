package com.fragpicker.knowledge.segment;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.knowledge.segment.SegmentService.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/segments")
public class SegmentController {
    private final SegmentService service;
    public SegmentController(SegmentService service) { this.service = service; }

    @PostMapping
    public ResponseEntity<Saved> save(@AuthenticationPrincipal CurrentUser user, @RequestBody Draft draft) {
        return ok(service.save(user.id(), draft));
    }
    @GetMapping
    public ResponseEntity<Page> list(@AuthenticationPrincipal CurrentUser user, @RequestParam(required=false) Long fragmentId,
                                     @RequestParam(required=false) Long before, @RequestParam(required=false) String keyword) {
        return ok(service.page(user.id(), fragmentId, before, keyword));
    }
    @GetMapping("/{id}")
    public ResponseEntity<Detail> get(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
        return ok(service.detail(user.id(), id));
    }
    @PutMapping("/{id}")
    public ResponseEntity<Saved> update(@AuthenticationPrincipal CurrentUser user, @PathVariable long id, @RequestBody Edit edit) {
        return ok(service.change(user.id(), id, edit));
    }
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
        service.remove(user.id(), id);
        return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
    private <T> ResponseEntity<T> ok(T value) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);
    }
}

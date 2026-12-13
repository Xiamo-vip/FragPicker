package com.fragpicker.knowledge.similarity;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.knowledge.similarity.DiscoveryService.Page;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/similarities/{id}/discovery")
public class DiscoveryController {
    private final DiscoveryService service;
    public DiscoveryController(DiscoveryService service) { this.service = service; }

    @GetMapping
    public ResponseEntity<Page> get(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
            @RequestParam(required=false) Long generation, @RequestParam(defaultValue="0") long after,
            @RequestParam(defaultValue="20") int limit) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(user.id(), id, generation, after, limit));
    }

    @PostMapping
    public ResponseEntity<Page> start(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
            @RequestParam long generation) {
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(service.start(user.id(), id, generation));
    }

    @DeleteMapping
    public ResponseEntity<Page> cancel(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
            @RequestParam long generation) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.cancel(user.id(), id, generation));
    }
}

package com.fragpicker.knowledge.graph;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1")
public class GraphController {
    private final GraphReadService service;
    public GraphController(GraphReadService service) { this.service=service; }
    @GetMapping("/concepts")
    public ResponseEntity<GraphReadService.Page> concepts(@AuthenticationPrincipal CurrentUser user,
            @RequestParam(defaultValue="") String query,@RequestParam(defaultValue="0") long after,
            @RequestParam(defaultValue="20") int limit,@RequestParam(required=false) String domain) { return ok(service.search(user.id(),query,after,limit,domain)); }
    @GetMapping("/concepts/{id}/segments")
    public ResponseEntity<GraphReadService.Mentions> mentions(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,
            @RequestParam(defaultValue="0") long afterFragment,@RequestParam(defaultValue="-1") int afterOrdinal,
            @RequestParam(defaultValue="20") int limit,@RequestParam(required=false) String domain) {
        return ok(service.mentions(user.id(),id,afterFragment,afterOrdinal,limit,domain));
    }
    @GetMapping("/graph/{id}")
    public ResponseEntity<GraphReadService.Local> local(@AuthenticationPrincipal CurrentUser user,
            @PathVariable long id,@RequestParam(defaultValue="30") int limit,@RequestParam(required=false) String domain) { return ok(service.local(user.id(),id,limit,domain)); }
    @GetMapping("/graph/evidence")
    public ResponseEntity<GraphReadService.EvidencePage> evidence(@AuthenticationPrincipal CurrentUser user,
            @RequestParam long source,@RequestParam long target,@RequestParam String kind,
            @RequestParam(defaultValue="10") int limit,@RequestParam(required=false) String domain) { return ok(service.evidence(user.id(),source,target,kind,limit,domain)); }
    private static <T> ResponseEntity<T> ok(T value) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value); }
}

package com.fragpicker.knowledge.graph;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/concepts")
public class ConceptMergeController {
    private final ConceptMergeService service;
    public ConceptMergeController(ConceptMergeService service) { this.service=service; }
    @PostMapping("/{id}/merge")
    public ResponseEntity<ConceptEditMapper.Node> merge(@AuthenticationPrincipal CurrentUser user,
            @PathVariable long id,@RequestBody ConceptMergeService.Merge body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.merge(user.id(),id,body));
    }
}

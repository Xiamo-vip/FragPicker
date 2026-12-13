package com.fragpicker.knowledge.similarity;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/similarities")
public class ComparisonController {
    private final ComparisonService service;

    public ComparisonController(ComparisonService service) { this.service = service; }

    @PostMapping("/{id}/compare/{reference}")
    public ResponseEntity<ContentComparison.Result> compare(@AuthenticationPrincipal CurrentUser user,
            @PathVariable long id, @PathVariable long reference) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.compare(user.id(), id, reference));
    }
}

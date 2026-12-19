package com.fragpicker.knowledge.graph;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/concepts")
public class ConceptEditController {
    private final ConceptEditService service;
    public ConceptEditController(ConceptEditService service) { this.service=service; }
    @PutMapping("/{id}")
    public ResponseEntity<ConceptEditMapper.Node> edit(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,
            @RequestBody ConceptEditService.Edit body) { return ok(service.edit(user.id(),id,body)); }
    @PostMapping("/{id}/aliases")
    public ResponseEntity<ConceptEditMapper.Node> alias(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,
            @RequestBody ConceptEditService.Alias body) { return ok(service.addAlias(user.id(),id,body)); }
    private static <T> ResponseEntity<T> ok(T value) { return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value); }
}

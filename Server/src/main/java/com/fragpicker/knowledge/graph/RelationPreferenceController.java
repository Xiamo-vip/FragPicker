package com.fragpicker.knowledge.graph;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/graph/preferences")
public class RelationPreferenceController {
    private final RelationPreferenceService service;
    public RelationPreferenceController(RelationPreferenceService service){this.service=service;}
    @GetMapping("/hidden")
    public ResponseEntity<RelationPreferenceService.HiddenPage> hidden(@AuthenticationPrincipal CurrentUser user,
        @RequestParam long focus,@RequestParam(defaultValue="0") long afterSource,@RequestParam(defaultValue="0") long afterTarget,
        @RequestParam(defaultValue="") String afterKind,@RequestParam(defaultValue="20") int limit) {
        return ok(service.hidden(user.id(),focus,afterSource,afterTarget,afterKind,limit));
    }
    @GetMapping
    public ResponseEntity<RelationPreferenceMapper.Preference> get(@AuthenticationPrincipal CurrentUser user,
        @RequestParam long source,@RequestParam long target,@RequestParam String kind) {
        return ok(service.get(user.id(),source,target,kind));
    }
    @PutMapping
    public ResponseEntity<RelationPreferenceMapper.Preference> edit(@AuthenticationPrincipal CurrentUser user,
        @RequestParam long source,@RequestParam long target,@RequestParam String kind,@RequestBody RelationPreferenceService.Edit body) {
        return ok(service.edit(user.id(),source,target,kind,body));
    }
    private static <T> ResponseEntity<T> ok(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}

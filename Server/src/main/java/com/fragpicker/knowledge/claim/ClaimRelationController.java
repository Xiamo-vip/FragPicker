package com.fragpicker.knowledge.claim;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/claims")
public class ClaimRelationController {
    private final ClaimRelationService service;
    public ClaimRelationController(ClaimRelationService service){this.service=service;}
    /** Reads persisted comparisons; GET never invokes a model or changes user data. */
    @GetMapping("/compare") public ResponseEntity<ClaimRelationService.Page> page(@AuthenticationPrincipal CurrentUser user,@RequestParam(required=false)Long fragmentId,
        @RequestParam(required=false)Long otherFragmentId,@RequestParam(required=false)ClaimComparison.Kind kind,@RequestParam(defaultValue="0")long after,
        @RequestParam(defaultValue="20")int limit,@RequestParam(defaultValue="false")boolean includeHidden){return ok(service.page(user.id(),fragmentId,otherFragmentId,kind,after,limit,includeHidden));}
    @GetMapping("/relations/{id}") public ResponseEntity<ClaimRelationService.View> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(service.get(user.id(),id));}
    @PutMapping("/relations/{id}") public ResponseEntity<ClaimRelationService.View> edit(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody ClaimRelationService.Edit body){return ok(service.edit(user.id(),id,body));}
    private static <T>ResponseEntity<T> ok(T body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
}

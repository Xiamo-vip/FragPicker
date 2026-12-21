package com.fragpicker.knowledge.claim;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/claims")
public class ClaimController {
    private final ClaimService service;
    public ClaimController(ClaimService service){this.service=service;}
    @GetMapping public ResponseEntity<ClaimService.Page> page(@AuthenticationPrincipal CurrentUser user,@RequestParam(required=false)Long fragmentId,
        @RequestParam(required=false)String query,@RequestParam(defaultValue="0")long after,@RequestParam(defaultValue="20")int limit,@RequestParam(defaultValue="false")boolean includeHidden){return ok(service.page(user.id(),fragmentId,query,after,limit,includeHidden));}
    @GetMapping("/{id}") public ResponseEntity<ClaimService.View> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(service.get(user.id(),id));}
    @PostMapping public ResponseEntity<ClaimService.Created> create(@AuthenticationPrincipal CurrentUser user,@RequestBody ClaimService.Create body){return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(service.create(user.id(),body));}
    @PutMapping("/{id}") public ResponseEntity<ClaimService.View> edit(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody ClaimService.Edit body){return ok(service.edit(user.id(),id,body));}
    @PostMapping("/{id}/hide") public ResponseEntity<ClaimService.View> hide(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody ClaimService.Revision body){return ok(service.hide(user.id(),id,body));}
    @PostMapping("/{id}/revalidate") public ResponseEntity<ClaimService.View> revalidate(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody ClaimService.Revision body){return ok(service.revalidate(user.id(),id,body));}
    private static <T> ResponseEntity<T> ok(T body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
}

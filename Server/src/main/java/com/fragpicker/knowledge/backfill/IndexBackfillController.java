package com.fragpicker.knowledge.backfill;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/backfills/index")
public class IndexBackfillController {
    private final IndexBackfillService service;
    public IndexBackfillController(IndexBackfillService service){this.service=service;}
    @PostMapping
    public ResponseEntity<IndexBackfillMapper.Task> create(@AuthenticationPrincipal CurrentUser user,
            @RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody IndexBackfillService.Create body){
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(service.create(user.id(),key,body));
    }
    @GetMapping
    public ResponseEntity<IndexBackfillService.Page> list(@AuthenticationPrincipal CurrentUser user,
            @RequestParam(defaultValue="0") long after,@RequestParam(defaultValue="20") int limit){return ok(service.list(user.id(),after,limit));}
    @GetMapping("/{id}")
    public ResponseEntity<IndexBackfillMapper.Task> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(service.get(user.id(),id));}
    @PostMapping("/{id}/{action:pause|resume|cancel}")
    public ResponseEntity<IndexBackfillMapper.Task> change(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,
            @PathVariable String action,@RequestBody IndexBackfillService.Change body){return ok(service.change(user.id(),id,action,body));}
    private static <T> ResponseEntity<T> ok(T body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
}

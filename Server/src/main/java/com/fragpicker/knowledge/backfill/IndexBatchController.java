package com.fragpicker.knowledge.backfill;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/backfills/index-batches")
public class IndexBatchController {
    private final IndexBatchService service;
    public IndexBatchController(IndexBatchService service){this.service=service;}
    @PostMapping("/previews")
    public ResponseEntity<IndexBatchService.View> preview(@AuthenticationPrincipal CurrentUser user,
        @RequestHeader(value="Idempotency-Key",required=false)String key,@RequestBody IndexBatchService.Selection body){
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(service.preview(user.id(),key,body));
    }
    @GetMapping public ResponseEntity<IndexBatchService.Page> list(@AuthenticationPrincipal CurrentUser user,
        @RequestParam(defaultValue="0")long after,@RequestParam(defaultValue="20")int limit){return ok(service.list(user.id(),after,limit));}
    @GetMapping("/{id}") public ResponseEntity<IndexBatchService.View> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(service.get(user.id(),id));}
    @GetMapping("/{id}/items") public ResponseEntity<IndexBatchService.Items> items(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,
        @RequestParam(defaultValue="0")int after,@RequestParam(defaultValue="20")int limit){return ok(service.items(user.id(),id,after,limit));}
    @PostMapping("/{id}/{action:confirm|pause|resume|cancel}")
    public ResponseEntity<IndexBatchService.View> change(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@PathVariable String action,
        @RequestBody IndexBatchService.Change body){return ok(service.change(user.id(),id,action,body));}
    @PostMapping("/{id}/items/{ordinal}/retry")
    public ResponseEntity<IndexBatchService.View> retry(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@PathVariable int ordinal,
        @RequestBody IndexBatchService.Change body){return ok(service.retry(user.id(),id,ordinal,body));}
    private static <T> ResponseEntity<T> ok(T body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
}

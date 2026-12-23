package com.fragpicker.ingestion.framebackfill;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController @Profile("database")
@RequestMapping("/api/v1/backfills/frame-embeddings")
public class FrameEmbeddingController {
    private final FrameEmbeddingService jobs;
    public FrameEmbeddingController(FrameEmbeddingService jobs){this.jobs=jobs;}
    @PostMapping public ResponseEntity<FrameEmbeddingService.View> create(@AuthenticationPrincipal CurrentUser user,
        @RequestHeader(value="Idempotency-Key",required=false) String key,@RequestBody FrameEmbeddingService.Create body){
        return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(jobs.create(user.id(),key,body));
    }
    @GetMapping public ResponseEntity<FrameEmbeddingService.Page> page(@AuthenticationPrincipal CurrentUser user,
        @RequestParam(defaultValue="0") long after,@RequestParam(defaultValue="20") int limit){return ok(jobs.page(user.id(),after,limit));}
    @GetMapping("/{id}") public ResponseEntity<FrameEmbeddingService.View> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(jobs.get(user.id(),id));}
    @PostMapping("/{id}/{action:pause|resume|retry|cancel}") public ResponseEntity<FrameEmbeddingService.View> change(
        @AuthenticationPrincipal CurrentUser user,@PathVariable long id,@PathVariable String action,@RequestBody FrameEmbeddingService.Change body){return ok(jobs.change(user.id(),id,action,body));}
    private static <T> ResponseEntity<T> ok(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}

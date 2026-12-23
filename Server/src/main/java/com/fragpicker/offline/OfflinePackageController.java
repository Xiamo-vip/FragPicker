package com.fragpicker.offline;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.*;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController @Profile("database") @RequestMapping("/api/v1")
public class OfflinePackageController {
    private final OfflinePackageContent content;private final OfflinePackageJobs jobs;
    public OfflinePackageController(OfflinePackageContent content,OfflinePackageJobs jobs){this.content=content;this.jobs=jobs;}
    @PostMapping("/offline-packages/preview") public ResponseEntity<OfflinePackageContent.Preview> preview(@AuthenticationPrincipal CurrentUser user,@RequestBody OfflinePackageProtocol.Selection input){return ok(content.preview(user.id(),input));}
    @PostMapping("/offline-packages") public ResponseEntity<OfflinePackageJobs.Mutation> submit(@AuthenticationPrincipal CurrentUser user,@RequestBody OfflinePackageProtocol.Request input){return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(jobs.submit(user.id(),input));}
    @GetMapping("/offline-packages") public ResponseEntity<OfflinePackageJobs.Page> page(@AuthenticationPrincipal CurrentUser user,@RequestParam(required=false)Long before,@RequestParam(defaultValue="20")int limit){return ok(jobs.page(user.id(),before,limit));}
    @GetMapping("/offline-packages/{id}") public ResponseEntity<OfflinePackageJobs.Meta> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(jobs.get(user.id(),id));}
    @PostMapping("/offline-packages/{id}/{action:cancel|pause|resume|retry}") public ResponseEntity<OfflinePackageJobs.Meta> action(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@PathVariable String action,@RequestBody OfflinePackageProtocol.Revision input){return ok(jobs.action(user.id(),id,action,input));}
    @PostMapping("/offline-packages/{id}/delta") public ResponseEntity<OfflinePackageJobs.Delta> delta(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody OfflinePackageProtocol.Known input){return ok(jobs.delta(user.id(),id,input));}
    @GetMapping("/offline-packages/{id}/manifest") public ResponseEntity<byte[]> manifest(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,HttpServletRequest request){return file(jobs.manifest(user.id(),id),request);}
    @GetMapping("/offline-packages/{id}/resources/{sha}") public ResponseEntity<byte[]> resource(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@PathVariable String sha,HttpServletRequest request){return file(jobs.resource(user.id(),id,sha),request);}
    @GetMapping("/sync/offline-packages") public ResponseEntity<OfflinePackageJobs.Changes> changes(@AuthenticationPrincipal CurrentUser user,@RequestParam(defaultValue="0")long after,@RequestParam(required=false)Long through,@RequestParam(defaultValue="50")int limit){return ok(jobs.changes(user.id(),after,through,limit));}
    private static ResponseEntity<byte[]> file(OfflinePackageJobs.File file,HttpServletRequest r){return OfflinePackageRanges.response(file,r.getHeader("Range"),r.getHeader("If-Match"),r.getHeader("If-Range"),r.getHeader("If-None-Match"),r.getMethod().equals("HEAD"));}
    @ExceptionHandler(ApiException.class) ResponseEntity<ApiError> error(ApiException e){return ResponseEntity.status(e.status()).contentType(MediaType.APPLICATION_JSON).cacheControl(CacheControl.noStore()).body(ApiError.of(e.code(),e.getMessage()));}
    @ExceptionHandler(HttpMessageNotReadableException.class) ResponseEntity<ApiError> invalid(){return error(OfflinePackageProtocol.invalid());}
    @ExceptionHandler(OfflinePackageRanges.InvalidRange.class) ResponseEntity<ApiError> range(OfflinePackageRanges.InvalidRange e){return ResponseEntity.status(HttpStatus.REQUESTED_RANGE_NOT_SATISFIABLE).contentType(MediaType.APPLICATION_JSON).header("Content-Range","bytes */"+e.size).cacheControl(CacheControl.noStore()).body(ApiError.of("OFFLINE_RANGE_INVALID","请核对已下载长度与资源版本"));}
    private static <T>ResponseEntity<T> ok(T v){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(v);}
}

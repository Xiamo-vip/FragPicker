package com.fragpicker.export;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController @Profile("database") @RequestMapping("/api/v1/exports")
public class ExportController {
 private final ExportContent content;private final ExportJobs jobs;
 public ExportController(ExportContent content,ExportJobs jobs){this.content=content;this.jobs=jobs;}
 @PostMapping("/preview") public ResponseEntity<ExportContent.Preview> preview(@AuthenticationPrincipal CurrentUser user,@RequestBody ExportProtocol.Selection selection){return ok(content.preview(user.id(),selection));}
 @PostMapping public ResponseEntity<ExportJobs.Mutation> submit(@AuthenticationPrincipal CurrentUser user,@RequestBody ExportProtocol.Request input){return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(jobs.submit(user.id(),input));}
 @GetMapping public ResponseEntity<ExportJobs.Page> page(@AuthenticationPrincipal CurrentUser user,@RequestParam(required=false)Long before,@RequestParam(defaultValue="20")int limit){return ok(jobs.page(user.id(),before,limit));}
 @GetMapping("/{id}") public ResponseEntity<ExportJobs.Meta> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(jobs.get(user.id(),id));}
 @PostMapping("/{id}/cancel") public ResponseEntity<ExportJobs.Meta> cancel(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody ExportProtocol.Cancel input){return ok(jobs.cancel(user.id(),id,input));}
 @GetMapping("/{id}/file") public ResponseEntity<byte[]> file(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){var f=jobs.download(user.id(),id);return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff").header(HttpHeaders.CONTENT_DISPOSITION,ContentDisposition.attachment().filename(f.filename()).build().toString()).contentType(MediaType.parseMediaType(f.contentType())).contentLength(f.bytes().length).body(f.bytes());}
 private static <T>ResponseEntity<T> ok(T body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
}

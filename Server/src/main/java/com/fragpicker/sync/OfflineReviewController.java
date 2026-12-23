package com.fragpicker.sync;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController @Profile("database") @RequestMapping("/api/v1/sync/reviews")
public class OfflineReviewController {
    private final OfflineReviewSync sync;private final OfflineReviewReader reader;
    public OfflineReviewController(OfflineReviewSync sync,OfflineReviewReader reader){this.sync=sync;this.reader=reader;}
    @PostMapping public ResponseEntity<OfflineReviewSync.Response> upload(@AuthenticationPrincipal CurrentUser user,@RequestBody OfflineReviewProtocol.Batch input,@RequestHeader(name=SyncIdentityService.HEADER,required=false)String expectedInstance){return ok(sync.upload(user.id(),input,expectedInstance));}
    @PostMapping("/state") public ResponseEntity<OfflineReviewReader.Snapshot> state(@AuthenticationPrincipal CurrentUser user,@RequestBody OfflineReviewProtocol.Cards input,@RequestHeader(name=SyncIdentityService.HEADER,required=false)String expectedInstance){return ok(reader.state(user.id(),input,expectedInstance));}
    @PostMapping("/receipts") public ResponseEntity<OfflineReviewReader.ReceiptPage> receipts(@AuthenticationPrincipal CurrentUser user,@RequestBody OfflineReviewProtocol.Receipts input,@RequestHeader(name=SyncIdentityService.HEADER,required=false)String expectedInstance){return ok(reader.receipts(user.id(),input,expectedInstance));}
    @ExceptionHandler(ApiException.class) ResponseEntity<ApiError> error(ApiException e){return ResponseEntity.status(e.status()).contentType(MediaType.APPLICATION_JSON).cacheControl(CacheControl.noStore()).body(ApiError.of(e.code(),e.getMessage()));}
    @ExceptionHandler(HttpMessageNotReadableException.class) ResponseEntity<ApiError> invalidJson(){var e=OfflineReviewProtocol.invalid();return error(e);}
    private static <T>ResponseEntity<T> ok(T value){return ResponseEntity.ok().contentType(MediaType.APPLICATION_JSON).cacheControl(CacheControl.noStore()).body(value);}
}

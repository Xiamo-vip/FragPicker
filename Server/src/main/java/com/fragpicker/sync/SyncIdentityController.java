package com.fragpicker.sync;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.transaction.annotation.*;
import org.springframework.web.bind.annotation.*;

@RestController @Profile("database") @RequestMapping("/api/v1/sync/identity")
public class SyncIdentityController {
    public record Identity(String version,String instanceId){}
    private final SyncIdentityService identity;private final OfflineReviewReader reader;
    public SyncIdentityController(SyncIdentityService identity,OfflineReviewReader reader){this.identity=identity;this.reader=reader;}
    @GetMapping @Transactional(readOnly=true,isolation=Isolation.REPEATABLE_READ)
    public ResponseEntity<Identity> get(@AuthenticationPrincipal CurrentUser user){reader.active(user.id());return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(new Identity(SyncIdentityService.VERSION,identity.current()));}
}

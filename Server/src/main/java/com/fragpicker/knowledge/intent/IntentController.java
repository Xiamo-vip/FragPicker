package com.fragpicker.knowledge.intent;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.knowledge.intent.IntentService.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/collection-intents")
public class IntentController {
    private final IntentService service;

    public IntentController(IntentService service) { this.service = service; }

    @GetMapping("/{id}")
    public ResponseEntity<Item> get(@AuthenticationPrincipal CurrentUser user, @PathVariable long id) {
        return ok(service.get(user.id(), id));
    }

    @PutMapping("/{id}")
    public ResponseEntity<Item> change(@AuthenticationPrincipal CurrentUser user, @PathVariable long id,
                                       @RequestBody Edit edit) {
        return ok(service.change(user.id(), id, edit));
    }

    @GetMapping
    public ResponseEntity<Page> list(@AuthenticationPrincipal CurrentUser user,
            @RequestParam(required = false) String kind, @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Long before, @RequestParam(defaultValue = "20") int limit) {
        return ok(service.page(user.id(), kind, keyword, before, limit));
    }

    private static <T> ResponseEntity<T> ok(T data) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(data);
    }
}

package com.fragpicker.review;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/reviews/recap")
public class DailyRecapController {
    private final DailyRecapService service;
    public DailyRecapController(DailyRecapService service){this.service=service;}
    @GetMapping public ResponseEntity<DailyRecapService.Recap> get(@AuthenticationPrincipal CurrentUser user){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(user.id()));}
}

package com.fragpicker.learning.report;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/reports")
public class ReportChatController {
    private final ReportChatService service;
    public ReportChatController(ReportChatService service){this.service=service;}
    @GetMapping("/{id}/interpretation-preview") public ResponseEntity<ReportChatService.Preview> preview(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.preview(user.id(),id));}
}

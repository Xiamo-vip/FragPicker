package com.fragpicker.review.chat;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.review.ReviewCardService;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/chat/sessions/{session}/messages/{turn}/review-questions")
public class ChatReviewController {
    private final ChatReviewService service;
    public ChatReviewController(ChatReviewService service){this.service=service;}
    @GetMapping public ResponseEntity<ChatReviewService.View> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long session,@PathVariable long turn) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(user.id(),session,turn));
    }
    @PostMapping("/approvals") public ResponseEntity<ReviewCardService.Created> approve(@AuthenticationPrincipal CurrentUser user,@PathVariable long session,@PathVariable long turn,@RequestBody ChatReviewService.Confirm input) {
        var result=service.approve(user.id(),session,turn,input);return ResponseEntity.status(result.reused()?HttpStatus.OK:HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(result);
    }
}

package com.fragpicker.review;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/reviews/drafts/jobs")
public class ReviewDraftApprovalController {
    private final ReviewDraftApprovalService service;
    public ReviewDraftApprovalController(ReviewDraftApprovalService service){this.service=service;}
    @PostMapping("/{id}/cards")
    public ResponseEntity<ReviewCardService.Created> approve(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody ReviewDraftApprovalService.Approval input){
        var result=service.approve(user.id(),id,input);
        return ResponseEntity.status(result.reused()?HttpStatus.OK:HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(result);
    }
}

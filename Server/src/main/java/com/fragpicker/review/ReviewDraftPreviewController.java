package com.fragpicker.review;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/reviews/drafts")
public class ReviewDraftPreviewController {
    public record Request(@JsonDeserialize(using=ReviewCardService.ExactLong.class) Long segmentId){}
    private final ReviewDraftPreviewService previews;
    public ReviewDraftPreviewController(ReviewDraftPreviewService previews){this.previews=previews;}
    @PostMapping("/preview")
    public ResponseEntity<ReviewDraftPreviewService.Preview> preview(@AuthenticationPrincipal CurrentUser user,@RequestBody Request input){
        if(input==null || input.segmentId()==null)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_REVIEW_SEGMENT","请选择有效知识片段");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(previews.preview(user.id(),input.segmentId()));
    }
}

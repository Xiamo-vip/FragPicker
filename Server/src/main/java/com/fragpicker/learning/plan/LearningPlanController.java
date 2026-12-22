package com.fragpicker.learning.plan;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/learning-plans")
public class LearningPlanController {
    private final LearningPlanPreviewService previews;private final LearningPlanService plans;
    public LearningPlanController(LearningPlanPreviewService previews,LearningPlanService plans){this.previews=previews;this.plans=plans;}
    @PostMapping("/preview") public ResponseEntity<LearningPlan.Draft> preview(@AuthenticationPrincipal CurrentUser user,@RequestBody LearningPlan.Request input){return ok(previews.preview(user.id(),input));}
    @PostMapping public ResponseEntity<LearningPlanService.Created> create(@AuthenticationPrincipal CurrentUser user,@RequestBody LearningPlan.Confirm input){return ok(plans.create(user.id(),input));}
    @GetMapping public ResponseEntity<LearningPlanService.Page> page(@AuthenticationPrincipal CurrentUser user,@RequestParam(required=false) Long topicId,@RequestParam(required=false) Long before,@RequestParam(defaultValue="20") int limit){return ok(plans.page(user.id(),topicId,before,limit));}
    @GetMapping("/{id}") public ResponseEntity<LearningPlanService.Detail> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(plans.get(user.id(),id));}
    @PutMapping("/{id}/steps/{stepId}/completion") public ResponseEntity<LearningPlanService.Completed> complete(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@PathVariable long stepId,@RequestBody LearningPlanService.Complete input){return ok(plans.complete(user.id(),id,stepId,input));}
    @DeleteMapping("/{id}") public ResponseEntity<Void> delete(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestParam(required=false) Long expectedRevision){plans.delete(user.id(),id,expectedRevision);return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();}
    private <T> ResponseEntity<T> ok(T body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
}

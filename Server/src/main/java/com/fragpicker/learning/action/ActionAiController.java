package com.fragpicker.learning.action;

import com.fragpicker.review.ReviewCardService;
import com.fragpicker.review.ReviewGenerationJobController;
import com.fragpicker.review.FeynmanPreviewController;

import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/actions/ai")
public class ActionAiController {
    public record Submit(@JsonDeserialize(using=ReviewCardService.ExactLong.class)Long segmentId,
                         @JsonDeserialize(using=FeynmanPreviewController.ExactText.class)String goal,
                         @JsonDeserialize(using=FeynmanPreviewController.ExactText.class)String inputFingerprint,
                         @JsonDeserialize(using=FeynmanPreviewController.ExactText.class)String pricingFingerprint,
                         @JsonDeserialize(using=ReviewGenerationJobController.ExactBoolean.class)Boolean confirmed){
        @Override public String toString(){return "Action AIJobSubmit[REDACTED]";}
    }
    public record Cancel(@JsonDeserialize(using=ReviewCardService.ExactLong.class)Long expectedRevision){}
    private final ActionAiJobService service;
    private final ActionAiPreviewService previews;
    private final ActionAiApprovalService approvals;
    public ActionAiController(ActionAiJobService service,ActionAiPreviewService previews,ActionAiApprovalService approvals){this.service=service;this.previews=previews;this.approvals=approvals;}
    public record PreviewInput(@JsonDeserialize(using=ReviewCardService.ExactLong.class)Long segmentId,@JsonDeserialize(using=FeynmanPreviewController.ExactText.class)String goal){@Override public String toString(){return "ActionAiPreviewInput[REDACTED]";}}
    @PostMapping("/preview") public ResponseEntity<ActionAiPreviewService.Preview> preview(@AuthenticationPrincipal CurrentUser user,@RequestBody PreviewInput input){if(input==null || input.segmentId()==null)throw ActionRules.invalid();return ok(previews.preview(user.id(),input.segmentId(),input.goal()));}
    @GetMapping("/capabilities") public ResponseEntity<ActionAiJobService.Capability> capabilities(){return ok(service.capabilities());}
    @PostMapping("/jobs") public ResponseEntity<ActionAiJobService.Job> submit(@AuthenticationPrincipal CurrentUser user,@RequestHeader(value="Idempotency-Key",required=false)String key,@RequestBody Submit input){
        if(input==null || input.segmentId()==null || input.confirmed()==null)throw new ApiException(HttpStatus.BAD_REQUEST,"ACTION_AI_CONFIRMATION_REQUIRED","请确认本次练习方向、片段和报价");
        return ResponseEntity.status(HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore()).body(service.submit(user.id(),key,new ActionAiQueue.Confirmation(input.segmentId(),input.goal(),input.inputFingerprint(),input.pricingFingerprint(),input.confirmed())));
    }
    @GetMapping("/jobs") public ResponseEntity<ActionAiJobService.Page> page(@AuthenticationPrincipal CurrentUser user,@RequestParam(defaultValue="0")long after,@RequestParam(defaultValue="20")int limit){return ok(service.page(user.id(),after,limit));}
    @GetMapping("/jobs/{id}") public ResponseEntity<ActionAiJobService.Detail> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(service.get(user.id(),id));}
    @PostMapping("/jobs/{id}/cancel") public ResponseEntity<ActionAiJobService.Job> cancel(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody Cancel input){return ok(service.cancel(user.id(),id,input==null?null:input.expectedRevision()));}
    @PostMapping("/jobs/{id}/actions") public ResponseEntity<ActionService.Created> approve(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody ActionAiApprovalService.Approval input){return ok(approvals.approve(user.id(),id,input));}
    private <T> ResponseEntity<T> ok(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}

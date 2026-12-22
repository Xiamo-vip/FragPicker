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
@RequestMapping("/api/v1/reviews/feynman")
public class FeynmanGenerationJobController {
    public record Submit(@JsonDeserialize(using=ReviewCardService.ExactLong.class)Long segmentId,
                         @JsonDeserialize(using=FeynmanPreviewController.ExactText.class)String learnerText,
                         @JsonDeserialize(using=FeynmanPreviewController.ExactText.class)String inputFingerprint,
                         @JsonDeserialize(using=FeynmanPreviewController.ExactText.class)String pricingFingerprint,
                         @JsonDeserialize(using=ReviewGenerationJobController.ExactBoolean.class)Boolean confirmed){
        @Override public String toString(){return "FeynmanJobSubmit[REDACTED]";}
    }
    public record Cancel(@JsonDeserialize(using=ReviewCardService.ExactLong.class)Long expectedRevision){}
    private final FeynmanGenerationJobService service;
    public FeynmanGenerationJobController(FeynmanGenerationJobService service){this.service=service;}
    @GetMapping("/capabilities") public ResponseEntity<FeynmanGenerationJobService.Capability> capabilities(){return ok(service.capabilities());}
    @PostMapping("/jobs") public ResponseEntity<FeynmanGenerationJobService.Job> submit(@AuthenticationPrincipal CurrentUser user,@RequestHeader(value="Idempotency-Key",required=false)String key,@RequestBody Submit input){
        if(input==null || input.segmentId()==null || input.confirmed()==null)throw new ApiException(HttpStatus.BAD_REQUEST,"FEYNMAN_CONFIRMATION_REQUIRED","请确认本次复述、片段和报价");
        return ResponseEntity.status(HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore()).body(service.submit(user.id(),key,new FeynmanGenerationQueue.Confirmation(input.segmentId(),input.learnerText(),input.inputFingerprint(),input.pricingFingerprint(),input.confirmed())));
    }
    @GetMapping("/jobs") public ResponseEntity<FeynmanGenerationJobService.Page> page(@AuthenticationPrincipal CurrentUser user,@RequestParam(defaultValue="0")long after,@RequestParam(defaultValue="20")int limit){return ok(service.page(user.id(),after,limit));}
    @GetMapping("/jobs/{id}") public ResponseEntity<FeynmanGenerationJobService.Detail> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(service.get(user.id(),id));}
    @PostMapping("/jobs/{id}/cancel") public ResponseEntity<FeynmanGenerationJobService.Job> cancel(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody Cancel input){return ok(service.cancel(user.id(),id,input==null?null:input.expectedRevision()));}
    private <T> ResponseEntity<T> ok(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}

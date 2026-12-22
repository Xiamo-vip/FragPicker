package com.fragpicker.review;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import java.io.IOException;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/reviews/drafts")
public class ReviewGenerationJobController {
    public static class ExactBoolean extends JsonDeserializer<Boolean> {
        @Override public Boolean deserialize(JsonParser p,DeserializationContext c)throws IOException{
            if(p.currentToken()==com.fasterxml.jackson.core.JsonToken.VALUE_TRUE)return true;
            if(p.currentToken()==com.fasterxml.jackson.core.JsonToken.VALUE_FALSE)return false;
            return (Boolean)c.handleUnexpectedToken(Boolean.class,p);
        }
    }
    public record Submit(@JsonDeserialize(using=ReviewCardService.ExactLong.class)Long segmentId,String inputFingerprint,String pricingFingerprint,
                         @JsonDeserialize(using=ExactBoolean.class)Boolean confirmed){}
    public record Cancel(@JsonDeserialize(using=ReviewCardService.ExactLong.class)Long expectedRevision){}
    private final ReviewGenerationJobService service;
    public ReviewGenerationJobController(ReviewGenerationJobService service){this.service=service;}
    @GetMapping("/capabilities") public ResponseEntity<ReviewGenerationJobService.Capability> capabilities(){return ok(service.capabilities());}
    @PostMapping("/jobs") public ResponseEntity<ReviewGenerationJobService.Job> submit(@AuthenticationPrincipal CurrentUser user,
        @RequestHeader(value="Idempotency-Key",required=false)String key,@RequestBody Submit input){
        if(input==null || input.segmentId()==null || input.confirmed()==null)throw new ApiException(HttpStatus.BAD_REQUEST,"REVIEW_CONFIRMATION_REQUIRED","请确认当前片段及报价");
        return ResponseEntity.status(HttpStatus.ACCEPTED).cacheControl(CacheControl.noStore()).body(service.submit(user.id(),key,new ReviewGenerationQueue.Confirmation(input.segmentId(),input.inputFingerprint(),input.pricingFingerprint(),input.confirmed())));
    }
    @GetMapping("/jobs") public ResponseEntity<ReviewGenerationJobService.Page> page(@AuthenticationPrincipal CurrentUser user,@RequestParam(defaultValue="0")long after,@RequestParam(defaultValue="20")int limit){return ok(service.page(user.id(),after,limit));}
    @GetMapping("/jobs/{id}") public ResponseEntity<ReviewGenerationJobService.Detail> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(service.get(user.id(),id));}
    @PostMapping("/jobs/{id}/cancel") public ResponseEntity<ReviewGenerationJobService.Job> cancel(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody Cancel input){return ok(service.cancel(user.id(),id,input==null?null:input.expectedRevision()));}
    private <T> ResponseEntity<T> ok(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}

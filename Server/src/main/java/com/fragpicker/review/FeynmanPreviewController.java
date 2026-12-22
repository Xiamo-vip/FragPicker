package com.fragpicker.review;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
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
public class FeynmanPreviewController {
    public static class ExactText extends JsonDeserializer<String>{
        @Override public String deserialize(JsonParser p,DeserializationContext context)throws java.io.IOException{
            var node=p.getCodec().readTree(p);
            if(!(node instanceof JsonNode n) || !n.isTextual())return (String)context.handleUnexpectedToken(String.class,p);
            return n.textValue();
        }
    }
    public record Request(@JsonDeserialize(using=ReviewCardService.ExactLong.class) Long segmentId,
                          @JsonDeserialize(using=ExactText.class) String learnerText){
        @Override public String toString(){return "FeynmanPreviewRequest[REDACTED]";}
    }
    private final FeynmanPreviewService previews;
    public FeynmanPreviewController(FeynmanPreviewService previews){this.previews=previews;}
    @PostMapping("/preview")
    public ResponseEntity<FeynmanPreviewService.Preview> preview(@AuthenticationPrincipal CurrentUser user,@RequestBody Request input){
        if(input==null || input.segmentId()==null)throw new ApiException(HttpStatus.BAD_REQUEST,"INVALID_FEYNMAN_SEGMENT","请选择有效知识片段");
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(previews.preview(user.id(),input.segmentId(),input.learnerText()));
    }
}

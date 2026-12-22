package com.fragpicker.knowledge.claim.compare;

import com.fasterxml.jackson.databind.JsonNode;
import com.fragpicker.auth.CurrentUser;
import com.fragpicker.common.api.ApiException;
import java.util.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/claims/compare")
public class ComparisonJobController {
    private final ComparisonJobService service;
    public ComparisonJobController(ComparisonJobService service){this.service=service;}
    private static ApiException bad(){return new ApiException(HttpStatus.BAD_REQUEST,"INVALID_COMPARISON_REQUEST","请按预览和确认格式提交");}
    private static void shape(JsonNode j,String... fields){if(j==null || !j.isObject() || j.size()!=fields.length || Arrays.stream(fields).anyMatch(f->!j.has(f)))throw bad();}
    private static String text(JsonNode j,String field){if(!j.path(field).isTextual())throw bad();return j.get(field).textValue();}
    private static long number(JsonNode j,String field){if(!j.path(field).isIntegralNumber() || !j.path(field).canConvertToLong())throw bad();return j.get(field).longValue();}
    private static boolean confirmed(JsonNode j){if(!j.path("confirmed").isBoolean())throw bad();return j.get("confirmed").booleanValue();}
    private static List<Long> videos(JsonNode j){if(!j.path("fragmentIds").isArray() || j.path("fragmentIds").size()>4)throw bad();var values=new ArrayList<Long>();for(var v:j.path("fragmentIds")){if(!v.isIntegralNumber() || !v.canConvertToLong())throw bad();values.add(v.longValue());}return values;}
    @PostMapping("/preview")public ResponseEntity<ComparisonJobService.Preview> preview(@AuthenticationPrincipal CurrentUser user,@RequestBody JsonNode body){shape(body,"fragmentIds");return ok(service.preview(user.id(),videos(body)));}
    @PostMapping("/jobs")public ResponseEntity<ComparisonJobService.View> create(@AuthenticationPrincipal CurrentUser user,@RequestHeader("Idempotency-Key")String key,@RequestBody JsonNode body){
        shape(body,"fragmentIds","inputFingerprint","pricingFingerprint","confirmed");return ResponseEntity.accepted().cacheControl(CacheControl.noStore()).body(service.create(user.id(),key,new ComparisonJobService.Create(videos(body),text(body,"inputFingerprint"),text(body,"pricingFingerprint"),confirmed(body))));}
    @GetMapping("/jobs")public ResponseEntity<ComparisonJobService.Page> list(@AuthenticationPrincipal CurrentUser user,@RequestParam(defaultValue="0")long after,@RequestParam(defaultValue="20")int limit){return ok(service.list(user.id(),after,limit));}
    @GetMapping("/jobs/{id}")public ResponseEntity<ComparisonJobService.Detail> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(service.get(user.id(),id));}
    @PostMapping("/jobs/{id}/cancel")public ResponseEntity<ComparisonJobService.View> cancel(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody JsonNode body){shape(body,"expectedRevision");return ok(service.change(user.id(),id,"cancel",new ComparisonJobService.Change(number(body,"expectedRevision"),false,null)));}
    @PostMapping("/jobs/{id}/resume")public ResponseEntity<ComparisonJobService.View> resume(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody JsonNode body){shape(body,"expectedRevision","confirmed","pricingFingerprint");return ok(service.change(user.id(),id,"resume",new ComparisonJobService.Change(number(body,"expectedRevision"),confirmed(body),text(body,"pricingFingerprint"))));}
    private static <T>ResponseEntity<T> ok(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}

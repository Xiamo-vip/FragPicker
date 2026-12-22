package com.fragpicker.review;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.review.ReviewScheduleService.*;
import java.time.Instant;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/reviews")
public class ReviewScheduleController {
    private final ReviewScheduleService reviews;
    public ReviewScheduleController(ReviewScheduleService reviews){this.reviews=reviews;}
    @PostMapping("/cards/{id}/events")
    public ResponseEntity<Accepted> submit(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody Submit input){
        var result=reviews.submit(user.id(),id,input);return ResponseEntity.status(result.reused()?HttpStatus.OK:HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(result);
    }
    @GetMapping("/cards/{id}/state")
    public ResponseEntity<Memory> state(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(reviews.get(user.id(),id));}
    @GetMapping("/cards/{id}/events")
    public ResponseEntity<History> history(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestParam(required=false) Long before,@RequestParam(defaultValue="20") int limit){return ok(reviews.history(user.id(),id,before,limit));}
    @GetMapping("/due")
    public ResponseEntity<DuePage> due(@AuthenticationPrincipal CurrentUser user,@RequestParam(defaultValue="20") int limit,
        @RequestParam(required=false) Instant asOf,@RequestParam(required=false) Instant afterDue,@RequestParam(required=false) Long afterId){return ok(reviews.due(user.id(),limit,asOf,afterDue,afterId));}
    private <T> ResponseEntity<T> ok(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}

package com.fragpicker.review;

import com.fragpicker.auth.CurrentUser;
import com.fragpicker.review.ReviewCardService.*;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/reviews/cards")
public class ReviewCardController {
    private final ReviewCardService cards;
    public ReviewCardController(ReviewCardService cards){this.cards=cards;}
    @PostMapping
    public ResponseEntity<Created> create(@AuthenticationPrincipal CurrentUser user,@RequestBody Create input){
        var result=cards.create(user.id(),input);
        return ResponseEntity.status(result.reused()?HttpStatus.OK:HttpStatus.CREATED).cacheControl(CacheControl.noStore()).body(result);
    }
    @GetMapping
    public ResponseEntity<Page> page(@AuthenticationPrincipal CurrentUser user,@RequestParam(required=false) Long segmentId,
                                    @RequestParam(required=false) Long before,@RequestParam(defaultValue="20") int limit){
        return ok(cards.page(user.id(),segmentId,before,limit));
    }
    @GetMapping("/{id}")
    public ResponseEntity<Detail> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(cards.get(user.id(),id));}
    @PutMapping("/{id}")
    public ResponseEntity<Detail> edit(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody Edit input){return ok(cards.edit(user.id(),id,input));}
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> remove(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestParam Long revision){
        cards.remove(user.id(),id,revision);return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();
    }
    private <T> ResponseEntity<T> ok(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}

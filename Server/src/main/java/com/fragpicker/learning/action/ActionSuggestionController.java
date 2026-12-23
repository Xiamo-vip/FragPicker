package com.fragpicker.learning.action;

import com.fragpicker.auth.CurrentUser;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/actions/suggestions")
public class ActionSuggestionController {
    private final ActionSuggestionService suggestions;
    public ActionSuggestionController(ActionSuggestionService suggestions){this.suggestions=suggestions;}
    @GetMapping("/capabilities") public ResponseEntity<ActionSuggestionService.Capability> capability(){return ok(suggestions.capabilities());}
    @PostMapping("/preview") public ResponseEntity<ActionSuggestions.Batch> preview(@AuthenticationPrincipal CurrentUser user,@RequestBody ActionCommands.Preview input){if(input==null)throw ActionRules.invalid();return ok(suggestions.preview(user.id(),ActionRules.positive(input.segmentId())));}
    @PostMapping("/approve") public ResponseEntity<ActionService.Created> approve(@AuthenticationPrincipal CurrentUser user,@RequestBody ActionSuggestionService.Approval input){return ok(suggestions.approve(user.id(),input));}
    private <T>ResponseEntity<T> ok(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}

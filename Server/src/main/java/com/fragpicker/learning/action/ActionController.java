package com.fragpicker.learning.action;

import com.fragpicker.auth.CurrentUser;
import java.time.LocalDate;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/actions")
public class ActionController {
    private final ActionService actions;private final ActionSourceService sources;
    public ActionController(ActionService actions,ActionSourceService sources){this.actions=actions;this.sources=sources;}
    @PostMapping("/preview") public ResponseEntity<ActionSourceService.Preview> preview(@AuthenticationPrincipal CurrentUser user,@RequestBody ActionCommands.Preview request){if(request==null)throw ActionRules.invalid();return ok(sources.preview(user.id(),ActionRules.positive(request.segmentId())));}
    @PostMapping public ResponseEntity<ActionService.Created> create(@AuthenticationPrincipal CurrentUser user,@RequestBody ActionCommands.Create input){return ok(actions.create(user.id(),input));}
    @GetMapping public ResponseEntity<ActionService.Page<ActionService.Item>> page(@AuthenticationPrincipal CurrentUser user,@RequestParam(required=false)String status,@RequestParam(required=false)Long fragmentId,@RequestParam(required=false)Long segmentId,@RequestParam(required=false)Long topicId,@RequestParam(required=false)Boolean overdue,@RequestParam(required=false)Long before,@RequestParam(defaultValue="20")int limit){return ok(actions.page(user.id(),status,fragmentId,segmentId,topicId,overdue,before,limit));}
    @GetMapping("/events") public ResponseEntity<ActionService.Page<ActionService.Event>> events(@AuthenticationPrincipal CurrentUser user,@RequestParam(required=false)@org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE)LocalDate fromDate,@RequestParam(required=false)@org.springframework.format.annotation.DateTimeFormat(iso=org.springframework.format.annotation.DateTimeFormat.ISO.DATE)LocalDate toDate,@RequestParam(required=false)Long before,@RequestParam(defaultValue="20")int limit){return ok(actions.events(user.id(),fromDate,toDate,before,limit));}
    @GetMapping("/progress") public ResponseEntity<ActionService.Progress> progress(@AuthenticationPrincipal CurrentUser user){return ok(actions.progress(user.id()));}
    @GetMapping("/{id}") public ResponseEntity<ActionService.Detail> get(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(actions.get(user.id(),id));}
    @PutMapping("/{id}") public ResponseEntity<ActionService.Changed> edit(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody ActionCommands.Edit input){return ok(actions.edit(user.id(),id,input));}
    @PutMapping("/{id}/completion") public ResponseEntity<ActionService.Changed> complete(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody ActionCommands.Completion input){return ok(actions.complete(user.id(),id,input));}
    @PutMapping("/{id}/source") public ResponseEntity<ActionService.Changed> source(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody ActionCommands.SourceBinding input){return ok(actions.bindSource(user.id(),id,input));}
    @DeleteMapping("/{id}") public ResponseEntity<Void> delete(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestParam(required=false)Long expectedRevision){actions.delete(user.id(),id,expectedRevision);return ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build();}
    private <T>ResponseEntity<T> ok(T value){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(value);}
}

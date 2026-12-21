package com.fragpicker.usage;

import com.fragpicker.auth.CurrentUser;
import java.time.LocalDate;
import org.springframework.context.annotation.Profile;
import org.springframework.http.*;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@Profile("database")
@RequestMapping("/api/v1/usage")
public class UsageController {
    private final UsageLedgerService ledger;
    public UsageController(UsageLedgerService ledger){this.ledger=ledger;}
    @GetMapping public ResponseEntity<UsageLedgerService.Summary> summary(@AuthenticationPrincipal CurrentUser user,
        @RequestParam(required=false)LocalDate fromDate,@RequestParam(required=false)LocalDate toDate){return ok(ledger.summary(user.id(),fromDate,toDate));}
    @GetMapping("/records") public ResponseEntity<UsageLedgerService.Page> records(@AuthenticationPrincipal CurrentUser user,
        @RequestParam(required=false)LocalDate fromDate,@RequestParam(required=false)LocalDate toDate,
        @RequestParam(defaultValue="0")long after,@RequestParam(defaultValue="20")int limit){return ok(ledger.list(user.id(),fromDate,toDate,after,limit));}
    @GetMapping("/records/{id}") public ResponseEntity<UsageMapper.Entry> record(@AuthenticationPrincipal CurrentUser user,@PathVariable long id){return ok(ledger.get(user.id(),id));}
    @GetMapping("/budget") public ResponseEntity<UsageLedgerService.BudgetView> budget(@AuthenticationPrincipal CurrentUser user){return ok(ledger.budget(user.id()));}
    @PutMapping("/budget") public ResponseEntity<UsageLedgerService.BudgetView> update(@AuthenticationPrincipal CurrentUser user,@RequestBody UsageLedgerService.Change body){return ok(ledger.update(user.id(),body));}
    private static <T> ResponseEntity<T> ok(T body){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body);}
}
